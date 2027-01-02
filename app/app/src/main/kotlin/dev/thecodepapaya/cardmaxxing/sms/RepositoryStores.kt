package dev.thecodepapaya.cardmaxxing.sms

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsStore
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.TemplateRepository
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/*
 * The parse pipeline's stores (core-parsing PipelineStores.kt) and the sms package's own, over the data package
 * repositories. Everything lands in the SQLCipher database (D33); raw SMS keep their parser version (D21).
 */

/** RawSmsStore: each write for one message runs in one transaction. */
class RepositoryRawSmsStore(private val data: DataModule) : RawSmsStore {
    override suspend fun find(id: RawSmsId): RawSms? = data.rawSms.get(id)

    override suspend fun fromSender(senderKey: String): List<RawSms> = data.rawSms.fromSender(senderKey)

    override suspend fun insertPending(sms: RawSms) {
        data.rawSms.insertIfAbsent(sms)
    }

    override suspend fun waitingForInstrument(): List<RawSms> =
        data.reviewQueue.openWithReasons(ReviewReason.INSTRUMENT_UNKNOWN).mapNotNull { data.rawSms.get(it.rawSmsId) }.sortedBy { it.receivedAt }

    override suspend fun discard(id: RawSmsId) {
        data.rawSms.deleteUnread(id)
    }

    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = data.reviewQueue.get(id)

    override suspend fun saveParsed(sms: RawSms, events: List<Event>, at: Instant, readAs: RawSms): Boolean =
        data.database.withWriteTransaction {
            if (RawSmsStore.settledByUser(data.rawSms.get(sms.id), readAs)) return@withWriteTransaction false
            data.rawSms.update(sms)
            data.events.replaceForRawSms(sms.id, events)
            val open = data.reviewQueue.get(sms.id)?.takeIf { it.resolvedAt == null }
            if (open != null) data.reviewQueue.resolve(sms.id, ReviewResolution.PARSED_BY_NEW_TEMPLATE, at)
            true
        }

    override suspend fun saveQueued(sms: RawSms, item: ReviewItem, readAs: RawSms, readItem: ReviewItem?): Boolean =
        data.database.withWriteTransaction {
            if (RawSmsStore.supersedes(data.rawSms.get(sms.id), readAs)) return@withWriteTransaction false
            if (RawSmsStore.declinedSince(data.reviewQueue.get(sms.id), readItem)) return@withWriteTransaction false
            data.rawSms.update(sms)
            data.events.replaceForRawSms(sms.id, emptyList())
            data.reviewQueue.put(item)
            true
        }
}

/** Template set and local state for the pipeline. */
class RepositoryPipelineTemplateStore(private val data: DataModule) : TemplateRepository {
    override suspend fun templates(): List<StoredTemplate> = data.templates.all()

    override suspend fun templateSetVersion(): Long = data.syncState.packVersion()

    override suspend fun saveState(state: TemplateLocalState) {
        // The pipeline only ever moves lastMatchedAt forward (TemplateLocalState.matched); recordMatch does the same.
        state.lastMatchedAt?.let { data.templates.recordMatch(state.templateId, it) }
    }

    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState, askedBy: String) {
        data.database.withWriteTransaction {
            data.templates.saveDirect(template, state.firstSeenAt, askedBy)
            state.lastMatchedAt?.let { data.templates.recordMatch(template.id, it) }
        }
    }
}

/**
 * D54 for the direct path: the backend wrote a template for one message (D55, after the user approved its scrubbed
 * preview, or a batch retry) and it passed the local test, so it was stored. Other stored messages that are
 * unparsed or in review may be in the same format, so [onDirectTemplateStored] starts the same re-parse a new
 * pack's templates start. Every other call goes straight to [delegate]. A failing hook never undoes the stored template.
 */
class DirectTemplateReparseTrigger(
    private val delegate: TemplateRepository,
    private val onDirectTemplateStored: suspend (SmsTemplate) -> Unit,
) : TemplateRepository by delegate {
    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState, askedBy: String) {
        delegate.saveDirect(template, state, askedBy)
        try {
            onDirectTemplateStored(template)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next pack with other templates or charging batch still re-parses; the message itself is already parsed.
        }
    }
}

class RepositoryBacklogQueries(private val data: DataModule) : BacklogQueries {
    override suspend fun rawWithStatus(vararg statuses: ParseStatus): List<RawSms> = data.rawSms.withStatus(*statuses)

    override suspend fun rawParsedByTemplates(templateIds: Collection<String>): List<RawSms> =
        data.rawSms.parsedByTemplates(templateIds)

    override suspend fun openReviewItems(vararg reasons: ReviewReason): List<ReviewItem> =
        if (reasons.isEmpty()) data.reviewQueue.open() else data.reviewQueue.openWithReasons(*reasons)

    override suspend fun withdrawnTemplateIds(): List<String> = data.templates.idsWithStatus(TemplateStatus.WITHDRAWN)

    override suspend fun rawParsedStructurally(senderKeys: Set<String>?): List<RawSms> =
        data.rawSms.parsedStructurally(senderKeys)

    override suspend fun raw(id: RawSmsId): RawSms? = data.rawSms.get(id)
}

class RepositoryInstrumentStore(private val data: DataModule) : InstrumentStore {
    override suspend fun <T> transaction(block: suspend () -> T): T = data.database.withWriteTransaction { block() }

    override suspend fun all(): List<Instrument> = data.instruments.getAll()

    override suspend fun get(id: InstrumentId): Instrument? = data.instruments.get(id)

    override suspend fun find(issuerId: String, kind: InstrumentKind, last4: String): Instrument? =
        data.instruments.find(issuerId, kind, last4)

    override suspend fun smsMessageCount(id: InstrumentId): Int = data.instruments.smsMessageCount(id)

    override suspend fun rekey(id: InstrumentId, issuerId: String): Instrument? =
        data.instrumentMerger.rekey(id, issuerId).id?.let { data.instruments.get(it) }

    override suspend fun lengthen(id: InstrumentId, ending: String): Instrument? =
        if (data.instrumentMerger.lengthen(id, ending)) data.instruments.get(id) else null

    override suspend fun separateEndings(issuerId: String) {
        data.instrumentMerger.separateEndings(issuerId)
    }

    override suspend fun insert(instrument: Instrument) {
        data.instruments.insert(instrument)
    }

    override suspend fun update(id: InstrumentId, change: (Instrument) -> Instrument): Instrument? = data.instruments.update(id, change)

    override suspend fun deleteIfUnused(id: InstrumentId) {
        data.instruments.deleteIfUnused(id)
    }
}

class RepositoryDerivedStore(private val data: DataModule) : DerivedStore {
    override suspend fun instruments(): List<Instrument> = data.instruments.getAll()

    override suspend fun allEvents(): List<Event> = data.events.getAll()

    override suspend fun arrivals(ids: List<RawSmsId>): Map<RawSmsId, Arrival> =
        data.rawSms.arrivals(ids).mapValues { (_, from) -> Arrival(from.first, from.second) }

    override suspend fun keepEstimates(events: List<MoneyEvent>) = data.events.keepEstimates(events)

    override suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>) {
        data.events.markDuplicates(duplicateOf)
    }

    override suspend fun replaceAnchors(anchors: List<BalanceAnchor>) {
        data.derivedCaches.replaceAnchors(anchors)
    }

    override suspend fun texts(senderKeys: Set<String>): List<SenderText> =
        data.rawSms.texts(senderKeys).map { SenderText(RawSmsId(it.id), it.senderKey, Instant.ofEpochMilli(it.receivedAt), it.body) }

    override suspend fun labelAccounts(kinds: Map<InstrumentId, AccountKind>) {
        for (account in data.instruments.getAll()) {
            if (account.isAccount && account.accountKind != kinds[account.id]) data.instruments.update(account.id) { it.copy(accountKind = kinds[it.id]) }
        }
    }

    override suspend fun labelAbroad(abroad: Map<InstrumentId, Abroad>) {
        for (i in data.instruments.getAll()) if (!i.isWallet && i.abroad != abroad[i.id]) data.instruments.update(i.id) { it.copy(abroad = abroad[it.id]) }
    }
}

/**
 * 8.7 "Merge", first row: the installed catalog names an issuer for a sender, so every card found under
 * `sender:<KEY>` takes that issuer, merging with the card that already has that identity. So does any other card with
 * a local issuer key (another sender of the same bank) that messages from listed senders of
 * exactly one issuer have reached: it is that bank's card, and does not wait for the next message to say so.
 * What the user answered about an account of such a sender, and the question itself, move to the issuer too (P105).
 * It also remembers which senders were ever listed, so that a later catalog without one does not take what it reported out
 * of the totals ("Own reports"). True when any card changed, or that set did.
 *
 * [banks] is what the bank-sender list adds to the catalog (header to issuer id, `BankSenderList.under`, D104): its
 * headers count as listed ones in all of this. [bankList] is that whole list, the headers the catalog decides
 * included: where the catalog gives a header to another issuer than the list, a card the phone had made under the
 * list's issuer moves to the catalog's.
 */
suspend fun rekeyForCatalog(
    data: DataModule,
    senders: List<Sender>,
    banks: Map<String, String> = emptyMap(),
    bankList: Map<String, String> = emptyMap(),
): Boolean {
    val catalog = senders.associate { it.key to it.issuerId }
    val issuers = banks + catalog
    return data.database.withWriteTransaction {
        val before = data.syncState.listedSenders()
        val everListed = before + issuers.keys
        if (everListed != before) data.syncState.setListedSenders(everListed)
        data.accountAnswers.follow(issuers)
        var changed = everListed != before
        if (correctBanks(data, catalog, bankList)) changed = true
        // Longest endings first: an ending that could be two accounts' must find both there, not join the first (8.7).
        val local = data.instruments.getAll().filter { IssuerKeys.isLocal(it.issuerId) }.sortedByDescending { it.last4.length }
        if (local.isEmpty()) return@withWriteTransaction changed
        val reachedBy = data.events.localCardSenders()
        for (card in local) {
            val issuer = card.issuerId?.let(IssuerKeys::senderOf)?.let(issuers::get)
                // Never back to a bank the user said this card is not from (P76).
                ?: reachedBy[card.id].orEmpty().mapNotNullTo(HashSet(), issuers::get).minus(card.movedFrom.toSet()).singleOrNull()
                ?: continue
            // A card merged away meanwhile is NotFound.
            val result = data.instrumentMerger.rekey(card.id, issuer)
            if (result is RekeyResult.Rekeyed || result is RekeyResult.Merged) changed = true
        }
        changed
    }
}

/**
 * Cards the phone made under the issuer the bank-sender list gives a header, when the catalog gives that header to
 * another: the catalog wins. Only a card found in messages, all of them from such headers of one catalog issuer, and
 * with no product chosen: what the user said about a card is never overruled. A card the user moved from the list's
 * issuer to another bank stays there, and answers to the header's right issuer too, so its messages stay with it.
 */
private suspend fun correctBanks(data: DataModule, catalog: Map<String, String>, bankList: Map<String, String>): Boolean {
    val corrected = catalog.filter { (key, issuer) -> bankList[key].let { it != null && it != issuer } }
    if (corrected.isEmpty()) return false
    val wrong = corrected.keys.mapTo(HashSet(), bankList::getValue)
    var changed = false
    for (card in data.instruments.getAll().sortedByDescending { it.last4.length }) {
        if (card.movedFrom.any(wrong::contains)) {
            val right = data.events.sendersOf(card.id).mapNotNull(corrected::get).distinct().filterNot(card::answersTo)
            if (right.isNotEmpty()) {
                data.instruments.update(card.id) { it.copy(movedFrom = it.movedFrom + right) }
                changed = true
            }
            continue
        }
        if (card.issuerId !in wrong || card.discoveredFrom == null || card.productId != null) continue
        val reporters = data.events.sendersOf(card.id)
        if (reporters.isEmpty() || reporters.any { bankList[it] != card.issuerId }) continue
        val issuer = reporters.map { corrected[it] }.distinct().singleOrNull() ?: continue
        val result = data.instrumentMerger.rekey(card.id, issuer)
        if (result is RekeyResult.Rekeyed || result is RekeyResult.Merged) changed = true
    }
    return changed
}
