package app.cccompare.android.sms

import app.cccompare.android.data.DataModule
import app.cccompare.core.model.BalanceAnchor
import app.cccompare.core.model.Event
import app.cccompare.core.model.EventId
import app.cccompare.core.model.Instrument
import app.cccompare.core.model.InstrumentKind
import app.cccompare.core.model.ParseStatus
import app.cccompare.core.model.RawSms
import app.cccompare.core.model.RawSmsId
import app.cccompare.core.model.ReviewItem
import app.cccompare.core.model.ReviewReason
import app.cccompare.core.model.ReviewResolution
import app.cccompare.core.model.template.SmsTemplate
import app.cccompare.core.model.template.TemplateStatus
import app.cccompare.core.ports.StoredTemplate
import java.time.Instant

/*
 * The sms package's stores over the data package repositories. Everything here lands in the SQLCipher database
 * (D33); raw SMS keep their parser version (D21).
 */

class RepositorySmsStore(private val data: DataModule) : SmsStore {
    override suspend fun raw(id: RawSmsId): RawSms? = data.rawSms.get(id)

    override suspend fun rawMany(ids: List<RawSmsId>): List<RawSms> = data.rawSms.getMany(ids)

    override suspend fun insertRawIfAbsent(sms: RawSms): Boolean = data.rawSms.insertIfAbsent(sms)

    override suspend fun updateRaw(sms: RawSms) {
        data.rawSms.update(sms)
    }

    override suspend fun rawWithStatus(vararg statuses: ParseStatus): List<RawSms> = data.rawSms.withStatus(*statuses)

    override suspend fun rawParsedByTemplates(templateIds: Collection<String>): List<RawSms> =
        data.rawSms.parsedByTemplates(templateIds)

    override suspend fun replaceEvents(id: RawSmsId, events: List<Event>) {
        data.events.replaceForRawSms(id, events)
    }

    override suspend fun reviewItem(id: RawSmsId): ReviewItem? = data.reviewQueue.get(id)

    override suspend fun openReviewItems(vararg reasons: ReviewReason): List<ReviewItem> =
        if (reasons.isEmpty()) data.reviewQueue.open() else data.reviewQueue.openWithReasons(*reasons)

    override suspend fun enqueueReview(item: ReviewItem): ReviewItem = data.reviewQueue.enqueue(item)

    override suspend fun resolveReview(id: RawSmsId, resolution: ReviewResolution, at: Instant) {
        data.reviewQueue.resolve(id, resolution, at)
    }
}

class RepositoryTemplateStore(private val data: DataModule) : SmsTemplateStore {
    override suspend fun forSender(senderKey: String): List<StoredTemplate> = data.templates.forSender(senderKey)

    override suspend fun storeCandidate(template: SmsTemplate, now: Instant) {
        data.templates.upsert(listOf(template), now)
    }

    override suspend fun recordMatch(templateId: String, receivedAt: Instant) {
        data.templates.recordMatch(templateId, receivedAt)
    }

    override suspend fun templateSetVersion(): Long = data.syncState.templateSetVersion()

    override suspend fun withdrawnIds(): List<String> = data.templates.idsWithStatus(TemplateStatus.WITHDRAWN)
}

class RepositoryInstrumentStore(private val data: DataModule) : InstrumentStore {
    override suspend fun all(): List<Instrument> = data.instruments.getAll()

    override suspend fun find(issuerId: String, kind: InstrumentKind, last4: String): Instrument? =
        data.instruments.find(issuerId, kind, last4)

    override suspend fun insert(instrument: Instrument) {
        data.instruments.insert(instrument)
    }

    override suspend fun save(instrument: Instrument) {
        data.instruments.save(instrument)
    }
}

class RepositoryDerivedStore(private val data: DataModule) : DerivedStore {
    override suspend fun instruments(): List<Instrument> = data.instruments.getAll()

    override suspend fun allEvents(): List<Event> = data.events.getAll()

    override suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>) {
        data.events.markDuplicates(duplicateOf)
    }

    override suspend fun replaceAnchors(anchors: List<BalanceAnchor>) {
        data.derivedCaches.replaceAnchors(anchors)
    }
}
