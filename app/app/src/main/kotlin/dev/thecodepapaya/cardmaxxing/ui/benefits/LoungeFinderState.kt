package dev.thecodepapaya.cardmaxxing.ui.benefits

import androidx.compose.runtime.Immutable
import dev.thecodepapaya.cardmaxxing.core.benefits.CardLounges
import dev.thecodepapaya.cardmaxxing.core.benefits.OpenLounge
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementState
import dev.thecodepapaya.cardmaxxing.core.model.EntitlementStatus
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeKind
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeZone
import dev.thecodepapaya.cardmaxxing.ui.common.Names
import dev.thecodepapaya.cardmaxxing.ui.format.Format

/** One of the user's cards at a lounge, and what is left on it there. */
@Immutable
data class LoungeAccess(
    val instrumentId: InstrumentId,
    val cardName: String,
    /** Last four digits, the compact label of the card's chip. */
    val last4: String,
    /** "2 left", "Unlimited", "None left", "Not unlocked yet"; null while the visits are not worked out. */
    val left: String?,
    /** At least one visit can be used now. */
    val open: Boolean,
)

/** The kinds a lounge can be looked for by. */
enum class LoungeChip(val label: String) { DOMESTIC("Domestic"), INTERNATIONAL("International"), RAILWAY("Railway") }

@Immutable
data class LoungeRow(
    val id: String,
    val name: String,
    val city: String,
    val kind: LoungeKind,
    /** "Domestic", "Domestic and international", "Railway"; what tells lounges of one building apart. */
    val label: String,
    /** The rest of the line: "Terminal 1 · BLR", "Howrah Junction · Platform 16". */
    val place: String,
    val chips: Set<LoungeChip>,
    val access: List<LoungeAccess>,
    /** Everything the search looks in, lower case. */
    val searched: String,
)

/** The lounges of one city. */
@Immutable
data class LoungeCity(val name: String, val rows: List<LoungeRow>)

/** What the sheet shows for a search and a choice of chips; [chip] is the one that is on, null for "All". */
@Immutable
data class LoungeFinderView(val chips: List<LoungeChip>, val chip: LoungeChip?, val cities: List<LoungeCity>, /** Said when [cities] is empty. */ val nothing: String)

/** Which lounges the user's cards open, and the search over them. Which card opens which room is [CardLounges]' alone. */
object LoungeFinder {
    val NO_LOUNGES = LoungeDirectory(documents = emptyList(), format = 1, lounges = emptyList(), places = emptyList(), programmes = emptyList())

    /** Every lounge at least one card opens, by city and name. */
    internal fun rows(names: Names, lounges: CardLounges, directory: LoungeDirectory, instruments: List<Instrument>, entitlements: EntitlementState?): List<LoungeRow> {
        val byCard = entitlements?.entitlements.orEmpty().groupBy { it.instrumentId }
        val open = HashMap<String, MutableList<Pair<Instrument, OpenLounge>>>()
        for (card in instruments) {
            val product = card.productId
            if (!card.isCard || card.archived || product == null) continue
            for (room in lounges.of(product)) open.getOrPut(room.lounge.id) { mutableListOf() } += card to room
        }
        return directory.lounges.mapNotNull { l ->
            val cards = open[l.id] ?: return@mapNotNull null
            val at = cards.first().second.place
            val railway = l.kind == LoungeKind.RAILWAY
            val access = cards.map { (card, room) ->
                val visits = CardLounges.visitsAt(room, byCard[card.id].orEmpty())
                val n = visits?.available ?: 0
                val unlimited = visits != null && visits.unlimited && visits.status == EntitlementStatus.UNLOCKED
                val left = when {
                    unlimited -> Format.UNLIMITED
                    visits?.available == null || visits.status == EntitlementStatus.NEEDS_SETUP -> null
                    n > 0 -> "$n left"
                    visits.status == EntitlementStatus.LOCKED -> "Not unlocked yet"
                    else -> "None left"
                }
                (if (unlimited) Int.MAX_VALUE else n) to LoungeAccess(card.id, names.withEnding(card), card.last4, left, open = unlimited || n > 0)
            }.sortedWith(compareBy({ -it.first }, { it.second.cardName })).map { it.second }
            val terminal = l.terminal?.let(Format::terminal)
            LoungeRow(
                id = l.id,
                name = l.name,
                city = at.city,
                kind = l.kind,
                label = when (l.zone) {
                    LoungeZone.DOMESTIC -> LoungeChip.DOMESTIC.label
                    LoungeZone.INTERNATIONAL -> LoungeChip.INTERNATIONAL.label
                    LoungeZone.BOTH -> "Domestic and international"
                    null -> LoungeChip.RAILWAY.label
                },
                place = listOfNotNull(if (railway) at.name else terminal, if (railway) terminal else at.code).joinToString(" · "),
                chips = when (l.zone) {
                    LoungeZone.DOMESTIC -> setOf(LoungeChip.DOMESTIC)
                    LoungeZone.INTERNATIONAL -> setOf(LoungeChip.INTERNATIONAL)
                    LoungeZone.BOTH -> setOf(LoungeChip.DOMESTIC, LoungeChip.INTERNATIONAL)
                    null -> setOf(LoungeChip.RAILWAY)
                },
                access = access,
                searched = listOfNotNull(l.name, at.city, at.code, at.name, l.terminal, terminal).joinToString("\n").lowercase(),
            )
        }.sortedWith(compareBy({ it.city }, { it.kind }, { it.name }))
    }

    /** [rows] a search leaves: [card]'s alone when given, of one kind when given. The chips do not change while typing. */
    fun view(rows: List<LoungeRow>, query: String = "", chip: LoungeChip? = null, card: InstrumentId? = null): LoungeFinderView {
        val mine = if (card == null) rows else rows.filter { r -> r.access.any { it.instrumentId == card } }
        val q = query.trim().lowercase()
        val chips = LoungeChip.entries.filter { c -> mine.any { c in it.chips } }.takeIf { it.size > 1 }.orEmpty()
        // A choice whose chip is gone cannot be seen or undone, so it no longer narrows anything.
        val on = chip?.takeIf { it in chips }
        return LoungeFinderView(
            chips = chips,
            chip = on,
            nothing = (if (card == null) "Your cards open" else "This card opens") + " no " + on?.label?.lowercase()?.plus(" ").orEmpty() + "lounge for \u201c${query.trim()}\u201d.",
            cities = mine.filter { (on == null || on in it.chips) && it.searched.contains(q) }.groupBy { it.city }.map { (city, found) -> LoungeCity(city, found) },
        )
    }
}
