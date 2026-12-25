package dev.thecodepapaya.cardmaxxing.data.repository

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.toEntity
import dev.thecodepapaya.cardmaxxing.data.toModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** What [InstrumentMerger.rekey] did. [id] is the instrument that now has the identity asked for, when there is one. */
sealed interface RekeyResult {
    val id: InstrumentId?

    /** No instrument has that id, for example because an earlier merge removed it. */
    data object NotFound : RekeyResult {
        override val id: InstrumentId? get() = null
    }

    /** It already had that issuer key. */
    data class Unchanged(override val id: InstrumentId) : RekeyResult

    /** No other instrument had the new identity: the issuer key was rewritten in place. */
    data class Rekeyed(override val id: InstrumentId) : RekeyResult

    /** Another instrument had the new identity: the two are one now. [id] survived, [removed] is gone. */
    data class Merged(override val id: InstrumentId, val removed: InstrumentId) : RekeyResult
}

/**
 * Changes an instrument's issuer key, and merges two instruments when that makes their identities equal
 * (phone-data-model.md 8.7, "Merge"). Everything happens in one transaction: nothing the user entered and no event
 * is lost, and an instrument id that survives never changes.
 *
 * The balance anchors and billing cycle estimates it moves are caches; after a [RekeyResult.Merged] the caller should
 * recompute them from the events as after any parse.
 */
class InstrumentMerger(private val db: AppDatabase) {
    private val instruments = db.instrumentDao()
    private val events = db.eventDao()
    private val manual = db.manualEntryDao()
    private val anchors = db.balanceAnchorDao()
    private val cycles = db.billingCycleEstimateDao()

    private val merges = MutableStateFlow<Map<InstrumentId, InstrumentId>>(emptyMap())

    /**
     * The merges since the app started: the id that is gone to the id that was kept. Set just before the transaction
     * commits, so a reader checks it against the stored instruments (UiSource.movedCards).
     */
    val merged: StateFlow<Map<InstrumentId, InstrumentId>> = merges.asStateFlow()

    /**
     * Gives instrument [id] the issuer key [issuerId]. A catalog issuer is never replaced by a local key.
     * Calling it again with the same arguments changes nothing.
     */
    suspend fun rekey(id: InstrumentId, issuerId: String): RekeyResult = db.withWriteTransaction {
        val moving = instruments.get(id.value)?.toModel() ?: return@withWriteTransaction RekeyResult.NotFound
        if (moving.issuerId == issuerId) return@withWriteTransaction RekeyResult.Unchanged(moving.id)
        require(moving.issuerId == null || IssuerKeys.isLocal(moving.issuerId) || !IssuerKeys.isLocal(issuerId)) {
            "a catalog issuer is never replaced by a local key"
        }
        val there = instruments.findByIdentity(issuerId, moving.toEntity().kind, moving.last4)?.toModel()
        if (there == null) {
            instruments.update(moving.copy(issuerId = issuerId, countedSenders = countedBy(moving)).toEntity())
            return@withWriteTransaction RekeyResult.Rekeyed(moving.id)
        }
        val survivor = survivorOf(moving, there)
        val other = if (survivor.id == moving.id) there else moving
        absorb(survivor, other, issuerId)
        merges.update { it + (other.id to survivor.id) }
        RekeyResult.Merged(survivor.id, other.id)
    }

    /**
     * Every instrument under [fromIssuerId] takes [toIssuerId]: a catalog now maps a sender to an issuer
     * (fromIssuerId = IssuerKeys.forSender(key)). One transaction; one result per instrument that was under the old key.
     */
    suspend fun rekeyIssuer(fromIssuerId: String, toIssuerId: String): List<RekeyResult> = db.withWriteTransaction {
        if (fromIssuerId == toIssuerId) return@withWriteTransaction emptyList()
        instruments.withIssuer(fromIssuerId).map { rekey(InstrumentId(it.id), toIssuerId) }
    }

    /** The one with a product, else the older (by discovery time, then id, so the choice never depends on call order). */
    private fun survivorOf(a: Instrument, b: Instrument): Instrument {
        if ((a.productId != null) != (b.productId != null)) return if (a.productId != null) a else b
        return minOf(a, b, compareBy<Instrument>({ it.discoveredAt }, { it.id.value }))
    }

    private suspend fun absorb(survivor: Instrument, other: Instrument, issuerId: String) {
        val from = other.id.value
        val to = survivor.id.value
        // Events first (manual ones are in this table too), then the user's own copies of the manual ones.
        events.forInstrument(from).forEach { events.setInstrument(it.id, to, repoint(it.payloadJson, to)) }
        manual.getAll().forEach { entry ->
            if (entry.toModel().event.instrumentId == other.id) manual.setPayload(entry.id, repoint(entry.payloadJson, to))
        }
        // Caches: the later reading of each balance kind; the survivor's estimate, or the other's when it has none.
        val kept = anchors.forInstrument(to).associateBy { it.kind }
        val moved = anchors.forInstrument(from).filter { a -> kept[a.kind].let { it == null || it.observedAt < a.observedAt } }
        anchors.deleteForInstrument(from)
        if (moved.isNotEmpty()) anchors.upsertAll(moved.map { it.copy(instrumentId = to) })
        val estimate = cycles.get(from)
        cycles.deleteForInstrument(from)
        if (estimate != null && cycles.get(to) == null) cycles.upsertAll(listOf(estimate.copy(instrumentId = to)))
        // The other row goes before the survivor takes the identity: the unique index allows only one at a time.
        check(instruments.delete(from) == 1) { "the merged instrument was not removed" }
        instruments.update(merged(survivor, other, issuerId).toEntity())
    }

    /** The sender a card was found from is the one that reports it (8.7); its key says so only until the card has a bank. */
    private fun countedBy(card: Instrument): List<String> =
        card.countedSenders.ifEmpty { listOfNotNull(card.issuerId?.let(IssuerKeys::senderOf)) }

    private fun merged(survivor: Instrument, other: Instrument, issuerId: String): Instrument {
        val productId = survivor.productId ?: other.productId
        return survivor.copy(
            issuerId = issuerId,
            productId = productId,
            nickname = survivor.nickname ?: other.nickname,
            discoveredAt = minOf(survivor.discoveredAt, other.discoveredAt),
            discoveredFrom = survivor.discoveredFrom ?: other.discoveredFrom,
            cardSince = survivor.cardSince ?: other.cardSince,
            statementDayOverride = survivor.statementDayOverride ?: other.statementDayOverride,
            archived = survivor.archived && other.archived,
            bankName = survivor.bankName ?: other.bankName,
            cardName = survivor.cardName ?: other.cardName,
            network = survivor.network ?: other.network,
            unlisted = productId == null && (survivor.unlisted || other.unlisted),
            creditLimit = survivor.creditLimit ?: other.creditLimit,
            dueDayOverride = survivor.dueDayOverride ?: other.dueDayOverride,
            declinedProductIds = (survivor.declinedProductIds + other.declinedProductIds).distinct(),
            countedSenders = (countedBy(survivor) + countedBy(other)).distinct(),
        )
    }

    /** The stored event with its instrument changed, written the way every event is written. */
    private fun repoint(payloadJson: String, instrumentId: String): String {
        val moved = JsonObject(CoreJson.parseToJsonElement(payloadJson).jsonObject + ("instrument_id" to JsonPrimitive(instrumentId)))
        return CoreJson.encodeToString(Event.serializer(), CoreJson.decodeFromJsonElement(Event.serializer(), moved))
    }
}
