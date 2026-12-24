package dev.thecodepapaya.cardmaxxing.sms

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.data.repository.RekeyResult
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsStore
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.TemplateRepository
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException

/*
 * The parse pipeline's stores (core-parsing PipelineStores.kt) and the sms package's own, over the data package
 * repositories. Everything lands in the SQLCipher database (D33); raw SMS keep their parser version (D21).
 */

/** RawSmsStore: each write for one message runs in one transaction. */
class RepositoryRawSmsStore(private val data: DataModule) : RawSmsStore {
    override suspend fun find(id: RawSmsId): RawSms? = data.rawSms.get(id)

    override suspend fun insertPending(sms: RawSms) {
        data.rawSms.insertIfAbsent(sms)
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

    override suspend fun templateSetVersion(): Long = data.syncState.templateSetVersion()

    override suspend fun saveState(state: TemplateLocalState) {
        // The pipeline only ever moves lastMatchedAt forward (TemplateLocalState.matched); recordMatch does the same.
        state.lastMatchedAt?.let { data.templates.recordMatch(state.templateId, it) }
    }

    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState) {
        data.database.withWriteTransaction {
            data.templates.upsert(listOf(template), state.firstSeenAt)
            state.lastMatchedAt?.let { data.templates.recordMatch(template.id, it) }
        }
    }
}

/**
 * D54 for the direct path: the backend wrote a template for one message (D55, after the user approved its scrubbed
 * preview, or a batch retry) and it passed the local test, so it was stored. Other stored messages that are
 * unparsed or in review may be in the same format, so [onDirectTemplateStored] starts the same re-parse the daily
 * template sync starts. Every other call goes straight to [delegate]. A failing hook never undoes the stored template.
 */
class DirectTemplateReparseTrigger(
    private val delegate: TemplateRepository,
    private val onDirectTemplateStored: suspend (SmsTemplate) -> Unit,
) : TemplateRepository by delegate {
    override suspend fun saveDirect(template: SmsTemplate, state: TemplateLocalState) {
        delegate.saveDirect(template, state)
        try {
            onDirectTemplateStored(template)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next daily template sync or charging batch still re-parses; the message itself is already parsed.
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
        data.rawSms.withStatus(ParseStatus.PARSED).filter { it.parsedBy == ParsedBy.STRUCTURAL && (senderKeys == null || it.senderKey in senderKeys) }

    override suspend fun raw(id: RawSmsId): RawSms? = data.rawSms.get(id)
}

class RepositoryInstrumentStore(private val data: DataModule) : InstrumentStore {
    override suspend fun all(): List<Instrument> = data.instruments.getAll()

    override suspend fun get(id: InstrumentId): Instrument? = data.instruments.get(id)

    override suspend fun find(issuerId: String, kind: InstrumentKind, last4: String): Instrument? =
        data.instruments.find(issuerId, kind, last4)

    override suspend fun findByDigits(kinds: Set<InstrumentKind>, last4: String): List<Instrument> =
        data.instruments.findByDigits(kinds, last4)

    override suspend fun isSoft(instrument: Instrument): Boolean = data.instruments.isSoft(instrument)

    override suspend fun smsMessageCount(id: InstrumentId): Int = data.instruments.smsMessageCount(id)

    override suspend fun rekey(id: InstrumentId, issuerId: String): Instrument? =
        data.instrumentMerger.rekey(id, issuerId).id?.let { data.instruments.get(it) }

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
        data.rawSms.getMany(ids).associate { it.id to Arrival(it.senderKey, it.receivedAt) }

    override suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>) {
        data.events.markDuplicates(duplicateOf)
    }

    override suspend fun replaceAnchors(anchors: List<BalanceAnchor>) {
        data.derivedCaches.replaceAnchors(anchors)
    }
}

/**
 * 8.7 "Merge", first row: the installed catalog names an issuer for a sender, so every card found under
 * `sender:<KEY>` takes that issuer, merging with the card that already has that identity. True when any card changed.
 */
suspend fun rekeyForCatalog(data: DataModule, senders: List<Sender>): Boolean {
    val local = data.instruments.getAll().mapNotNullTo(HashSet()) { IssuerKeys.senderOf(it.issuerId) }
    if (local.isEmpty()) return false
    var changed = false
    for (sender in senders) {
        if (sender.kind == SenderKind.PROMOTIONAL || sender.key !in local) continue
        val results = data.instrumentMerger.rekeyIssuer(IssuerKeys.forSender(sender.key), sender.issuerId)
        if (results.any { it is RekeyResult.Rekeyed || it is RekeyResult.Merged }) changed = true
    }
    return changed
}
