package dev.thecodepapaya.cardmaxxing.data.repository

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.core.domain.MaskedEndings
import dev.thecodepapaya.cardmaxxing.core.domain.newInstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PrintedEnding
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.EventEntity
import dev.thecodepapaya.cardmaxxing.data.EventSourceColumn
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
 * Changes an instrument's issuer key or an account's ending, and merges two instruments when they turn out to be one
 * (phone-data-model.md 8.7, "Merge" and "One account, several endings"). Everything happens in one transaction: nothing the user entered and no event
 * is lost, and an instrument id that survives never changes.
 *
 * The balance anchors and billing cycle estimates it moves are caches; after a [RekeyResult.Merged] the caller should
 * recompute them from the events as after any parse.
 */
class InstrumentMerger(private val db: AppDatabase, private val wording: () -> Wording) {
    private val instruments = db.instrumentDao()
    private val events = db.eventDao()
    private val manual = db.manualEntryDao()
    private val anchors = db.balanceAnchorDao()
    private val cycles = db.billingCycleEstimateDao()
    private val rawSms = db.rawSmsDao()

    private val merges = MutableStateFlow<Map<InstrumentId, InstrumentId>>(emptyMap())

    /**
     * The merges since the app started: the id that is gone to the id that was kept. Set just before the transaction
     * commits, so a reader checks it against the stored instruments (UiSource.movedCards).
     */
    val merged: StateFlow<Map<InstrumentId, InstrumentId>> = merges.asStateFlow()

    /**
     * Gives instrument [id] the issuer key [issuerId]. A bank's issuer id is never replaced by a local key. With
     * [remember] the user named another bank than the one the card's messages are from (8.7, "The user names another
     * bank"): the card keeps the issuer it leaves ([Instrument.movedFrom]), so that bank's messages still find it.
     * [cardKind] is given when the user says the card is of the other card kind; what only a credit card has goes then.
     * Calling it again with the same arguments changes nothing.
     */
    suspend fun rekey(id: InstrumentId, issuerId: String, remember: Boolean = false, cardKind: InstrumentKind? = null): RekeyResult = db.withWriteTransaction {
        val stored = instruments.get(id.value)?.toModel() ?: return@withWriteTransaction RekeyResult.NotFound
        require(!stored.isWallet) { "a wallet is its provider's" }
        val moving = if (cardKind == null) stored else stored.ofKind(cardKind)
        if (moving.issuerId == issuerId && moving.kind == stored.kind) return@withWriteTransaction RekeyResult.Unchanged(moving.id)
        require(moving.issuerId == null || IssuerKeys.isLocal(moving.issuerId) || !IssuerKeys.isLocal(issuerId)) {
            "a catalog issuer is never replaced by a local key"
        }
        val known = instruments.withIssuer(issuerId).map { it.toModel() }.filter { it.kind == moving.kind }
        val left = listOfNotNull(moving.issuerId).filter { remember && !IssuerKeys.isLocal(it) }
        val result = when (val match = MaskedEndings.match(known, moving.last4)) {
            is MaskedEndings.Match.Same -> merge(moving, match.instrument, issuerId, left)
            is MaskedEndings.Match.Longer -> merge(moving, match.instrument, issuerId, left)
            MaskedEndings.Match.None -> {
                instruments.update(moving.copy(issuerId = issuerId, countedSenders = countedBy(moving), movedFrom = (moving.movedFrom + left).distinct() - issuerId).toEntity())
                RekeyResult.Rekeyed(moving.id)
            }
        }
        if (moving.isAccount) separateEndings(issuerId)
        result
    }

    private fun Instrument.ofKind(cardKind: InstrumentKind): Instrument {
        require(isCard && (cardKind == InstrumentKind.CREDIT_CARD || cardKind == InstrumentKind.DEBIT_CARD)) { "only a card has the other card kind" }
        return if (cardKind == InstrumentKind.CREDIT_CARD) copy(kind = cardKind) else copy(kind = cardKind, creditLimit = null, statementDayOverride = null, dueDayOverride = null)
    }

    /** [left] is the issuer the user moved [a] away from, if any. */
    private suspend fun merge(a: Instrument, b: Instrument, issuerId: String, left: List<String> = emptyList()): RekeyResult.Merged {
        val survivor = survivorOf(a, b)
        val other = if (survivor.id == a.id) b else a
        absorb(survivor, other, issuerId, left)
        merges.update { it + (other.id to survivor.id) }
        return RekeyResult.Merged(survivor.id, other.id)
    }

    /** A message printed more digits of account [id]: [ending] replaces the shorter one it was known by. False when it is unknown. */
    suspend fun lengthen(id: InstrumentId, ending: String): Boolean = db.withWriteTransaction {
        val account = instruments.get(id.value)?.toModel() ?: return@withWriteTransaction false
        require(account.isAccount && ending.endsWith(account.last4)) { "only a longer ending of the same account replaces one" }
        instruments.update(account.copy(last4 = ending).toEntity()) == 1
    }

    /**
     * 8.7, "One account, several endings": where accounts of [issuerId] share their last digits, a message that prints
     * only those could be about any of them. Its events move from the account that had taken them to the account of just
     * that ending, made here when there is none. What a message printed is read from its stored text; manual entries,
     * and a message that cannot be told, stay. True when anything moved. Again, it changes nothing.
     */
    suspend fun separateEndings(issuerId: String): Boolean = db.withWriteTransaction {
        val known = accountsOf(issuerId)
        class Printed(val on: Instrument, val ending: String, val sms: RawSms, val events: List<EventEntity>)
        val short = known.filter { a -> known.any { MaskedEndings.shareAnEnding(a.last4, it.last4) } }.flatMap { account ->
            events.forInstrument(account.id.value).filter { it.source == EventSourceColumn.SMS }.groupBy { it.rawSmsId }.mapNotNull { (raw, of) ->
                val sms = raw?.let { rawSms.get(it) }?.toModel() ?: return@mapNotNull null
                PrintedEnding.of(sms.body, account.last4, wording().lexicon)?.takeIf { it != account.last4 }?.let { Printed(account, it, sms, of) }
            }
        }
        var moved = false
        // The longest first, and the oldest: a shorter ending may belong with the account a longer one gets.
        for (p in short.sortedWith(compareBy({ -it.ending.length }, { it.sms.receivedAt }, { it.sms.id.value }))) {
            val to = when (val match = MaskedEndings.match(accountsOf(issuerId), p.ending)) {
                is MaskedEndings.Match.Same -> match.instrument
                is MaskedEndings.Match.Longer -> match.instrument.also { lengthen(it.id, p.ending) }
                MaskedEndings.Match.None -> p.on.copy(
                    id = freeId(issuerId, p.ending), last4 = p.ending, nickname = null,
                    discoveredAt = p.sms.receivedAt, discoveredFrom = p.sms.id, cardSince = null, statementDayOverride = null, accountKind = null, abroad = null,
                ).also { instruments.insert(it.toEntity()) }
            }
            if (to.id == p.on.id) continue
            p.events.forEach { events.setInstrument(it.id, to.id.value, repoint(it.payloadJson, to.id.value)) }
            moved = true
        }
        moved
    }

    /**
     * Brings every stored account in line with 8.7, "One account, several endings": those an older version kept apart
     * (4082 and 774082) become one, and what is ambiguous stands apart. True when anything changed; the caller then
     * recomputes the caches. Again, it changes nothing.
     */
    suspend fun settleEndings(): Boolean = db.withWriteTransaction {
        var changed = false
        for (issuerId in instruments.getAll().map { it.toModel() }.filter { it.isAccount }.mapNotNull { it.issuerId }.distinct()) {
            if (separateEndings(issuerId)) changed = true
            while (true) {
                val (short, long) = MaskedEndings.samePair(accountsOf(issuerId)) ?: break
                merge(short, long, issuerId)
                changed = true
            }
        }
        changed
    }

    private suspend fun accountsOf(issuerId: String): List<Instrument> =
        instruments.withIssuer(issuerId).map { it.toModel() }.filter { it.kind == InstrumentKind.BANK_ACCOUNT }

    private suspend fun freeId(issuerId: String, ending: String): InstrumentId {
        val base = newInstrumentId(issuerId, InstrumentKind.BANK_ACCOUNT, ending)
        return generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base#$it" }.first { instruments.get(it) == null }.let(::InstrumentId)
    }

    /**
     * Every instrument under [fromIssuerId] takes [toIssuerId]: a catalog now maps a sender to an issuer
     * (fromIssuerId = IssuerKeys.forSender(key)). One transaction; one result per instrument that was under the old key.
     */
    suspend fun rekeyIssuer(fromIssuerId: String, toIssuerId: String): List<RekeyResult> = db.withWriteTransaction {
        if (fromIssuerId == toIssuerId) return@withWriteTransaction emptyList()
        // Longest endings first: an ending that could be two accounts' must find both there, not join the first.
        instruments.withIssuer(fromIssuerId).sortedByDescending { it.last4.length }.map { rekey(InstrumentId(it.id), toIssuerId) }
    }

    /** The one with a product, else the older (by discovery time, then id, so the choice never depends on call order). */
    private fun survivorOf(a: Instrument, b: Instrument): Instrument {
        if ((a.productId != null) != (b.productId != null)) return if (a.productId != null) a else b
        return minOf(a, b, compareBy<Instrument>({ it.discoveredAt }, { it.id.value }))
    }

    private suspend fun absorb(survivor: Instrument, other: Instrument, issuerId: String, left: List<String>) {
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
        instruments.update(merged(survivor, other, issuerId, left).toEntity())
    }

    /** The sender a card was found from is the one that reports it (8.7); its key says so only until the card has a bank. */
    private fun countedBy(card: Instrument): List<String> =
        card.countedSenders.ifEmpty { listOfNotNull(card.issuerId?.let(IssuerKeys::senderOf)) }

    private fun merged(survivor: Instrument, other: Instrument, issuerId: String, left: List<String>): Instrument {
        val productId = survivor.productId ?: other.productId
        // Under one key that goes on saying who reports it, nothing the user chose is not a choice.
        val nobodyChosen = survivor.issuerId == issuerId && other.issuerId == issuerId && (survivor.countedSenders + other.countedSenders).isEmpty()
        return survivor.copy(
            issuerId = issuerId,
            last4 = maxOf(survivor.last4, other.last4, compareBy { it.length }),
            productId = productId,
            nickname = survivor.nickname ?: other.nickname,
            discoveredAt = minOf(survivor.discoveredAt, other.discoveredAt),
            discoveredFrom = survivor.discoveredFrom ?: other.discoveredFrom,
            cardSince = survivor.cardSince ?: other.cardSince,
            statementDayOverride = survivor.statementDayOverride ?: other.statementDayOverride,
            archived = survivor.archived && other.archived,
            cardName = survivor.cardName ?: other.cardName,
            network = survivor.network ?: other.network,
            unlisted = productId == null && (survivor.unlisted || other.unlisted),
            creditLimit = survivor.creditLimit ?: other.creditLimit,
            dueDayOverride = survivor.dueDayOverride ?: other.dueDayOverride,
            declinedProductIds = (survivor.declinedProductIds + other.declinedProductIds).distinct(),
            countedSenders = if (nobodyChosen) emptyList() else (countedBy(survivor) + countedBy(other)).distinct(),
            movedFrom = (survivor.movedFrom + other.movedFrom + left).distinct() - issuerId,
            countsInSpend = survivor.countsInSpend || other.countsInSpend,
        )
    }

    /** The stored event with its instrument changed, written the way every event is written. */
    private fun repoint(payloadJson: String, instrumentId: String): String {
        val moved = JsonObject(CoreJson.parseToJsonElement(payloadJson).jsonObject + ("instrument_id" to JsonPrimitive(instrumentId)))
        return CoreJson.encodeToString(Event.serializer(), CoreJson.decodeFromJsonElement(Event.serializer(), moved))
    }
}
