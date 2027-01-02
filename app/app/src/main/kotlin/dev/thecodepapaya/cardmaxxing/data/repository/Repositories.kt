package dev.thecodepapaya.cardmaxxing.data.repository

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.PackEntity
import dev.thecodepapaya.cardmaxxing.data.PackPartEntity
import dev.thecodepapaya.cardmaxxing.data.EventEntity
import dev.thecodepapaya.cardmaxxing.data.EventSourceColumn
import dev.thecodepapaya.cardmaxxing.data.RawSmsText
import dev.thecodepapaya.cardmaxxing.data.RupeeAmountEntity
import dev.thecodepapaya.cardmaxxing.data.SaidSpendEntity
import dev.thecodepapaya.cardmaxxing.data.RupeeEstimateEntity
import dev.thecodepapaya.cardmaxxing.data.SyncStateEntity
import dev.thecodepapaya.cardmaxxing.data.dbName
import dev.thecodepapaya.cardmaxxing.data.senderEntities
import dev.thecodepapaya.cardmaxxing.data.toEntity
import dev.thecodepapaya.cardmaxxing.data.toEstimateEntity
import dev.thecodepapaya.cardmaxxing.data.toModel
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.DateWindow
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.IssuerKeys
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.ports.AccountAnswers
import dev.thecodepapaya.cardmaxxing.data.AccountAnswerEntity
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.RupeeSource
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.estimated
import dev.thecodepapaya.cardmaxxing.core.model.isUnconverted
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import dev.thecodepapaya.cardmaxxing.core.model.withRupees
import dev.thecodepapaya.cardmaxxing.core.ports.StoredTemplate
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** Cards and bank accounts (user data, never rebuilt). */
class InstrumentRepository(private val db: AppDatabase) {
    private val dao = db.instrumentDao()

    fun observeAll(): Flow<List<Instrument>> = dao.observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun getAll(): List<Instrument> = dao.getAll().map { it.toModel() }

    suspend fun get(id: InstrumentId): Instrument? = dao.get(id.value)?.toModel()

    /** Identity lookup (issuerId, kind, last4) of the Instrument KDoc. */
    suspend fun find(issuerId: String?, kind: InstrumentKind, last4: String): Instrument? =
        dao.findByIdentity(issuerId, InstrumentKind.serializer().dbName(kind), last4)?.toModel()

    /** Inserts a newly discovered instrument; throws if one with the same identity exists. */
    suspend fun insert(instrument: Instrument) = dao.insert(instrument.toEntity())

    suspend fun save(instrument: Instrument) = dao.upsert(instrument.toEntity())

    /** Maps a card to a catalog product (null to unmap). Returns false when no such instrument exists. */
    suspend fun setProduct(id: InstrumentId, productId: String?): Boolean {
        val current = get(id) ?: return false
        require(current.isCard || productId == null) { "only a card maps to a product" }
        return dao.setProduct(id.value, productId) == 1
    }

    suspend fun setArchived(id: InstrumentId, archived: Boolean): Boolean = dao.setArchived(id.value, archived) == 1

    /**
     * Reads, changes and writes one instrument in one transaction, so two edits never lose each other's fields.
     * [change] must keep the id and the identity (issuer key, kind, digits); an issuer key and an ending change only
     * through [InstrumentMerger]. Returns the stored result, or null when no such instrument exists.
     */
    suspend fun update(id: InstrumentId, change: (Instrument) -> Instrument): Instrument? = db.withWriteTransaction {
        val current = dao.get(id.value)?.toModel() ?: return@withWriteTransaction null
        val changed = change(current)
        require(changed.id == current.id && changed.issuerId == current.issuerId && changed.kind == current.kind && changed.last4 == current.last4) {
            "update must keep the instrument's id and identity"
        }
        if (changed != current) dao.update(changed.toEntity())
        changed
    }

    /** Every instrument under one issuer key, oldest first. */
    suspend fun withIssuer(issuerId: String): List<Instrument> = dao.withIssuer(issuerId).map { it.toModel() }

    /** How many different messages gave the instrument an event (8.7 step 5: fewer than two is not "the only card" yet). */
    suspend fun smsMessageCount(id: InstrumentId): Int = dao.smsMessageCount(id.value)

    /** Deletes an instrument that has no events and that the user has not changed. False when it was kept or unknown. */
    suspend fun deleteIfUnused(id: InstrumentId): Boolean = dao.deleteIfUnused(id.value) == 1
}

/** Raw SMS, the source of truth (D21). */
class RawSmsRepository(private val db: AppDatabase) {
    private val dao = db.rawSmsDao()

    suspend fun get(id: RawSmsId): RawSms? = dao.get(id.value)?.toModel()

    suspend fun getMany(ids: List<RawSmsId>): List<RawSms> =
        ids.chunked(SQL_BATCH).flatMap { chunk -> dao.getMany(chunk.map { it.value }) }
            .map { it.toModel() }.sortedWith(compareBy({ it.receivedAt }, { it.id.value }))

    suspend fun exists(id: RawSmsId): Boolean = dao.exists(id.value)

    /** Whether a message of [senderKey] with exactly the text [body], received from [from] to [to], is stored. */
    suspend fun hasText(senderKey: String, body: String, from: Instant, to: Instant): Boolean =
        dao.hasText(senderKey, body, from.toEpochMilli(), to.toEpochMilli())

    /** Stores a new message. False when the same id is already stored (re-import of the same SMS). */
    suspend fun insertIfAbsent(sms: RawSms): Boolean = dao.insertIfAbsent(sms.toEntity()) != -1L

    suspend fun update(sms: RawSms) = dao.upsert(sms.toEntity())

    suspend fun withStatus(vararg statuses: ParseStatus): List<RawSms> =
        dao.withStatus(statuses.map { ParseStatus.serializer().dbName(it) }).map { it.toModel() }

    suspend fun parsedByTemplates(templateIds: Collection<String>): List<RawSms> =
        templateIds.toList().chunked(SQL_BATCH).flatMap { dao.parsedByTemplates(it) }.map { it.toModel() }

    /** Messages the structural extractor parsed, from [senderKeys] or, when null, from any sender. */
    suspend fun parsedStructurally(senderKeys: Set<String>?): List<RawSms> {
        val status = ParseStatus.serializer().dbName(ParseStatus.PARSED)
        val by = ParsedBy.serializer().dbName(ParsedBy.STRUCTURAL)
        val rows = if (senderKeys == null) dao.parsedBy(status, by) else senderKeys.toList().chunked(SQL_BATCH).flatMap { dao.parsedByFrom(status, by, it) }
        return rows.map { it.toModel() }
    }

    /** Every stored message from one sender key, oldest first. */
    suspend fun fromSender(senderKey: String): List<RawSms> = dao.fromSender(senderKey).map { it.toModel() }

    /** Sender key and arrival time of the stored messages [ids]; unknown ids are left out. The text is not read. */
    suspend fun arrivals(ids: Collection<RawSmsId>): Map<RawSmsId, Pair<String, Instant>> =
        ids.map { it.value }.chunked(SQL_BATCH).flatMap { dao.arrivals(it) }
            .associate { RawSmsId(it.id) to (it.senderKey to Instant.ofEpochMilli(it.receivedAt)) }

    /** Every message of [senderKeys] that is not held or waiting to be read. */
    suspend fun texts(senderKeys: Collection<String>): List<RawSmsText> =
        senderKeys.chunked(SQL_BATCH).flatMap { dao.texts(it, ParseStatus.serializer().dbName(ParseStatus.PENDING)) }

    suspend fun getAll(): List<RawSms> = dao.getAll().map { it.toModel() }

    fun observeCount(): Flow<Int> = dao.observeCount()

    /**
     * Deletes a message nothing was read from (still PENDING or IN_REVIEW) and its review item. False when it was kept
     * or unknown. Raw messages are otherwise never deleted (D21): only 8.5 does, for a sender the phone never came to know.
     */
    suspend fun deleteUnread(id: RawSmsId): Boolean = db.withWriteTransaction {
        val unread = listOf(ParseStatus.PENDING, ParseStatus.IN_REVIEW).map { ParseStatus.serializer().dbName(it) }
        (dao.delete(id.value, unread) == 1).also { if (it) db.reviewQueueDao().delete(id.value) }
    }
}

/**
 * The events table (derived) plus manual entries (user data). SMS-derived events are replaced per raw SMS;
 * manual events are written to both manual_entries and events. Every read gives a payment in another currency the rupee
 * value it has: the user's (rupee_amounts), else the phone's estimate (rupee_estimates; phone-data-model.md 8.8). The stored
 * event stays as its message told it.
 */
class EventRepository(private val db: AppDatabase) {
    private val events = db.eventDao()
    private val manual = db.manualEntryDao()
    private val rupees = db.rupeeAmountDao()
    private val estimates = db.rupeeEstimateDao()
    private val saidSpends = db.saidSpendDao()

    fun observeAll(): Flow<List<Event>> =
        combine(
            events.observeAll(), rupees.observeAll().distinctUntilChanged(), estimates.observeAll().distinctUntilChanged(),
        ) { rows, typed, estimated -> rows.map { it.toModel() }.inRupees(typed, estimated) }

    suspend fun getAll(): List<Event> = events.getAll().read()

    private suspend fun List<EventEntity>.read(): List<Event> = map { it.toModel() }.inRupees(rupees.getAll(), estimates.getAll())

    /** Applied only where the message gave no rupees: a value the bank stated is never replaced. */
    private fun List<Event>.inRupees(typed: List<RupeeAmountEntity>, estimated: List<RupeeEstimateEntity>): List<Event> {
        val byUser = typed.associate { it.eventId to Paise(it.amount) }
        val byPhone = estimated.associateBy { it.eventId }
        return map { e ->
            if (e !is MoneyEvent || !e.isUnconverted) return@map e
            val own = byPhone[e.id.value]?.takeIf { it.currency == e.foreign?.currency }?.let { e.estimated(it.toModel()) } ?: e
            byUser[e.id.value]?.let { own.withRupees(it, RupeeSource.USER) } ?: own
        }
    }

    /** Keeps the estimates [events] carry (ForeignEstimator). */
    suspend fun keepEstimates(events: List<MoneyEvent>) = estimates.upsertAll(events.mapNotNull { it.toEstimateEntity() })

    /**
     * Keeps the rupee value the user typed for event [id], or forgets it when [amount] is null. False, and nothing is
     * kept, when there is no such event or its message states the rupees itself.
     */
    suspend fun setRupees(id: EventId, amount: Paise?, now: Instant): Boolean {
        require(amount == null || amount.value > 0) { "a rupee value is above zero" }
        return db.withWriteTransaction {
            if (events.get(id.value)?.toModel()?.isUnconverted != true) return@withWriteTransaction false
            if (amount == null) rupees.delete(id.value) else rupees.upsert(RupeeAmountEntity(id.value, amount.value, now.toEpochMilli()))
            true
        }
    }

    /** The payments the user said are spends and no transfers of their own (8.2, P98). */
    fun observeSaidSpends(): Flow<Set<EventId>> =
        saidSpends.observeIds().distinctUntilChanged().map { ids -> ids.mapTo(HashSet()) { EventId(it) } }

    /** Keeps that payment [id] was a spend, or forgets it when [said] is false. False, and nothing is kept, when there is no such spend. */
    suspend fun setSaidSpend(id: EventId, said: Boolean, now: Instant): Boolean = db.withWriteTransaction {
        if (events.get(id.value)?.toModel() !is Spend) return@withWriteTransaction false
        if (said) saidSpends.upsert(SaidSpendEntity(id.value, now.toEpochMilli())) else saidSpends.delete(id.value)
        true
    }

    /** Events not marked as UPI duplicates. Only tests use it: the screens deduplicate [observeAll] themselves. */
    suspend fun getCounted(): List<Event> = events.getAllNotDuplicate().read()

    /** Events on one instrument whose India date is inside [window]. */
    suspend fun forInstrument(id: InstrumentId, window: DateWindow): List<Event> =
        events.forInstrumentBetween(id.value, window.start.toString(), window.end.toString()).read()

    suspend fun forRawSms(id: RawSmsId): List<Event> = events.forRawSms(id.value).read()

    /** Replaces every event derived from [rawSmsId] with [derived] in one transaction (parse or re-parse). */
    suspend fun replaceForRawSms(rawSmsId: RawSmsId, derived: List<Event>) {
        derived.forEach { e ->
            val src = e.source
            require(src is EventSource.Sms && src.rawSmsId == rawSmsId) { "event ${e.id.value} is not from $rawSmsId" }
        }
        db.withWriteTransaction {
            events.deleteForRawSms(rawSmsId.value)
            if (derived.isNotEmpty()) events.upsertAll(derived.map { it.toEntity() })
        }
    }

    /**
     * Gives every SMS-derived spend and refund the category [decide] answers for its merchant key and present category,
     * keeping duplicate marks. Manual entries are the user's own and stay. Returns how many events changed.
     */
    suspend fun recategorise(decide: (merchantKey: String?, category: String?) -> String?): Int = db.withWriteTransaction {
        val changed = events.withSourceAndTypes(EventSourceColumn.SMS, listOf("spend", "refund")).mapNotNull { row ->
            val event = row.toModel()
            val updated = when (event) {
                is Spend -> event.copy(category = decide(event.merchantKey, event.category))
                is Refund -> event.copy(category = decide(event.merchantKey, event.category))
                else -> event
            }
            if (updated == event) null else updated.toEntity(duplicateOf = row.duplicateOf?.let(::EventId))
        }
        if (changed.isNotEmpty()) events.upsertAll(changed)
        changed.size
    }

    /** The keys of the senders whose messages gave card [id] an event. */
    suspend fun sendersOf(id: InstrumentId): Set<String> = events.sendersOf(id.value).toSet()

    /** For each card with a local issuer key that messages reached: the keys of the senders they came from. */
    suspend fun localCardSenders(): Map<InstrumentId, Set<String>> =
        events.localCardSenders().groupBy({ InstrumentId(it.instrumentId) }, { it.senderKey }).mapValues { it.value.toSet() }

    suspend fun manualEntries(): List<ManualEntry> = manual.getAll().map { it.toModel() }

    /** Saves a manual entry and its event. The event's source must be Manual and its id the entry id. */
    suspend fun saveManual(entry: ManualEntry) {
        require(entry.event.source == EventSource.Manual) { "manual entries hold Manual events" }
        require(entry.event.id == entry.id) { "entry id and event id differ" }
        db.withWriteTransaction {
            manual.upsert(entry.toEntity())
            events.upsertAll(listOf(entry.event.toEntity()))
        }
    }

    suspend fun deleteManual(id: EventId): Boolean = db.withWriteTransaction {
        events.delete(id.value)
        rupees.delete(id.value)
        estimates.delete(id.value)
        manual.delete(id.value) == 1
    }

    /**
     * First half of a rebuild (phone-data-model.md section 10): drop every SMS-derived event and re-insert the
     * manual ones from manual_entries. The caller then re-parses raw_sms.
     */
    suspend fun resetDerived() {
        db.withWriteTransaction {
            events.deleteBySource(EventSourceColumn.SMS)
            events.deleteBySource(EventSourceColumn.MANUAL)
            val entries = manual.getAll().map { it.toModel() }
            if (entries.isNotEmpty()) events.upsertAll(entries.map { it.event.toEntity() })
        }
    }

    /** Stores UpiDeduplicator's result: removed id to the kept id it duplicates. Replaces earlier marks. */
    suspend fun markDuplicates(duplicateOf: Map<EventId, EventId>) {
        db.withWriteTransaction {
            events.clearDuplicates()
            duplicateOf.forEach { (removed, kept) -> events.markDuplicate(removed.value, kept.value) }
        }
    }
}

/** Synced template records plus the phone-only template_state (template-format.md section 10). */
class TemplateRepository(private val db: AppDatabase) {
    private val dao = db.templateDao()
    private val marks = db.syncStateDao()

    /**
     * Upserts synced templates by id. Sender rows are replaced; template_state gets a row with firstSeenAt = [now] only
     * if none exists, so lastMatchedAt and firstSeenAt survive upserts.
     *
     * A sender this phone got a template for directly ([saveDirect]) is kept while the synced version does not name it:
     * the server names an unverified sender in its answer only (8.1). Once a version names it, the server has it, and
     * from then on the server alone says whether the template is for that sender.
     */
    suspend fun upsert(templates: List<SmsTemplate>, now: Instant) {
        if (templates.isEmpty()) return
        db.withWriteTransaction {
            templates.forEach { t ->
                val asked = askedBy(t.id)
                val unnamed = asked.filter { it !in t.senders }
                if (unnamed.size != asked.size) setAskedBy(t.id, unnamed)
                store(if (unnamed.isEmpty()) t else t.copy(senders = t.senders + unnamed), now)
            }
        }
    }

    /** Stores [template], which the backend returned for a message from sender key [askedBy], and remembers that it did. */
    suspend fun saveDirect(template: SmsTemplate, now: Instant, askedBy: String) {
        db.withWriteTransaction {
            val asked = (askedBy(template.id) + askedBy).distinct()
            setAskedBy(template.id, asked)
            store(template.copy(senders = (template.senders + asked).distinct()), now)
        }
    }

    private suspend fun store(t: SmsTemplate, now: Instant) {
        dao.upsert(t.toEntity())
        dao.deleteSenders(t.id)
        dao.insertSenders(t.senderEntities())
        dao.insertStateIfAbsent(TemplateLocalState(t.id, now, null).toEntity())
    }

    private suspend fun askedBy(templateId: String): List<String> =
        marks.get(KEY_ASKED_BY + templateId)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    private suspend fun setAskedBy(templateId: String, senders: List<String>) {
        if (senders.isEmpty()) marks.delete(KEY_ASKED_BY + templateId) else marks.put(SyncStateEntity(KEY_ASKED_BY + templateId, senders.joinToString(",")))
    }

    suspend fun get(id: String): StoredTemplate? {
        val t = dao.get(id) ?: return null
        val state = dao.getState(id) ?: return null
        return StoredTemplate(t.toModel(), state.toModel())
    }

    suspend fun all(): List<StoredTemplate> = withStates(dao.getAll().map { it.toModel() })

    /** Candidates for one sender key, ordered by priority descending then id. */
    suspend fun forSender(senderKey: String): List<StoredTemplate> = withStates(dao.forSender(senderKey).map { it.toModel() })

    suspend fun idsWithStatus(status: TemplateStatus): List<String> =
        dao.idsWithStatus(TemplateStatus.serializer().dbName(status))

    /** After a matched outcome: lastMatchedAt never moves backwards. */
    suspend fun recordMatch(templateId: String, receivedAt: Instant) {
        db.withWriteTransaction {
            val current = dao.getState(templateId)?.toModel() ?: TemplateLocalState(templateId, receivedAt, null)
            dao.upsertState(current.matched(receivedAt).toEntity())
        }
    }

    private suspend fun withStates(templates: List<SmsTemplate>): List<StoredTemplate> {
        if (templates.isEmpty()) return emptyList()
        val states = templates.map { it.id }.chunked(SQL_BATCH)
            .flatMap { dao.getStates(it) }
            .associate { it.templateId to it.toModel() }
        return templates.mapNotNull { t -> states[t.id]?.let { StoredTemplate(t, it) } }
    }

    private companion object {
        /** sync_state, one row per directly fetched template: the sender keys it was fetched for and no sync has named yet. */
        const val KEY_ASKED_BY = "template_asked_by:"
    }
}

/** What the user answered to "Is this your account?" (phone-data-model.md 8.7, P105). Never sent, and no rebuild touches it. */
class AccountAnswerRepository(private val db: AppDatabase) : AccountAnswers {
    private val dao = db.accountAnswerDao()

    /** Every answer, newest first: true for the user's own. */
    fun observeAll(): Flow<Map<UnprovenAccount, Boolean>> =
        dao.observeAll().map { rows -> rows.associate { UnprovenAccount(it.issuerId, it.ending) to it.mine } }.distinctUntilChanged()

    /** Under the sender's own key too: it may have had no bank the phone knew when the user answered. */
    override suspend fun isMine(senderKey: String, issuerId: String, ending: String): Boolean =
        (dao.get(issuerId, ending) ?: dao.get(IssuerKeys.forSender(senderKey), ending))?.mine == true

    /** Keeps the answer, or forgets it when [mine] is null. Returns the answer there was. */
    suspend fun set(account: UnprovenAccount, mine: Boolean?, now: Instant): Boolean? = db.withWriteTransaction {
        val before = dao.get(account.issuerId, account.ending)?.mine
        if (mine == null) dao.delete(account.issuerId, account.ending)
        else dao.upsert(AccountAnswerEntity(account.issuerId, account.ending, mine, now.toEpochMilli()))
        before
    }

    /** The senders in [issuers] (header to issuer id) have a bank now: answers and open questions under their own keys go under it. An answer it has stands. */
    suspend fun follow(issuers: Map<String, String>) = db.withWriteTransaction {
        for (key in dao.issuerKeys()) {
            val issuer = IssuerKeys.senderOf(key)?.let(issuers::get) ?: continue
            dao.moveAnswers(key, issuer)
            dao.deleteOf(key)
            dao.moveQuestions(key, issuer)
        }
    }
}

/** The manual review queue (D19). One item per raw SMS. */
class ReviewQueueRepository(private val db: AppDatabase) {
    private val dao = db.reviewQueueDao()

    fun observeOpen(): Flow<List<ReviewItem>> = dao.observeOpen().map { rows -> rows.map { it.toModel() } }

    suspend fun open(): List<ReviewItem> = dao.getOpen().map { it.toModel() }

    suspend fun openWithReasons(vararg reasons: ReviewReason): List<ReviewItem> =
        dao.getOpenWithReasons(reasons.map { ReviewReason.serializer().dbName(it) }).map { it.toModel() }

    suspend fun get(id: RawSmsId): ReviewItem? = dao.get(id.value)?.toModel()

    /**
     * Queues a message, or updates its open item: the reason changes, attempts goes up by one and createdAt is kept.
     * A previously resolved item is reopened.
     */
    suspend fun enqueue(item: ReviewItem): ReviewItem = db.withWriteTransaction {
        val existing = dao.get(item.rawSmsId.value)?.toModel()
        val merged = if (existing == null) {
            item
        } else {
            item.copy(createdAt = existing.createdAt, attempts = maxOf(item.attempts, existing.attempts + 1), resolvedAt = null, resolution = null)
        }
        dao.upsert(merged.toEntity())
        merged
    }

    /** Stores [item] exactly as given. The pipeline does its own counting: not every run is an attempt (P30). */
    suspend fun put(item: ReviewItem) = dao.upsert(item.toEntity())

    suspend fun resolve(id: RawSmsId, resolution: ReviewResolution, at: Instant): Boolean =
        dao.resolve(id.value, at.toEpochMilli(), ReviewResolution.serializer().dbName(resolution)) == 1

    suspend fun remove(id: RawSmsId): Boolean = dao.delete(id.value) == 1
}

/** Derived caches: balance anchors and billing cycle estimates. Recomputable from events at any time. */
class DerivedCacheRepository(private val db: AppDatabase) {
    private val anchors = db.balanceAnchorDao()
    private val cycles = db.billingCycleEstimateDao()

    fun observeAnchors(): Flow<List<BalanceAnchor>> = anchors.observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun anchors(): List<BalanceAnchor> = anchors.getAll().map { it.toModel() }

    suspend fun replaceAnchors(all: List<BalanceAnchor>) {
        db.withWriteTransaction {
            anchors.deleteAll()
            if (all.isNotEmpty()) anchors.upsertAll(all.map { it.toEntity() })
        }
    }

    fun observeBillingCycles(): Flow<List<BillingCycleEstimate>> = cycles.observeAll().map { rows -> rows.map { it.toModel() } }

    suspend fun billingCycle(id: InstrumentId): BillingCycleEstimate? = cycles.get(id.value)?.toModel()

    suspend fun billingCycles(): List<BillingCycleEstimate> = cycles.getAll().map { it.toModel() }

    suspend fun replaceBillingCycles(all: List<BillingCycleEstimate>, computedAt: Instant) {
        db.withWriteTransaction {
            cycles.deleteAll()
            if (all.isNotEmpty()) cycles.upsertAll(all.map { it.toEntity(computedAt) })
        }
    }
}

/** The stored data packs and their parts (data-pack.md section 8). What may be stored or used is [dev.thecodepapaya.cardmaxxing.pack.PackStore]'s to decide. */
class PackRepository(private val db: AppDatabase) {
    private val dao = db.packDao()

    /** Newest first. */
    suspend fun versions(): List<Long> = dao.versions()

    suspend fun signed(version: Long): ByteArray? = dao.get(version)?.signed

    /** A part's bytes, read in pieces: Android's cursor window holds 2 MB. */
    suspend fun part(sha256: String): ByteArray? {
        val size = dao.partSize(sha256) ?: return null
        val out = ByteArrayOutputStream(size)
        while (out.size() < size) out.write(dao.partPiece(sha256, out.size() + 1, PIECE) ?: return null)
        return out.toByteArray()
    }

    suspend fun put(version: Long, signed: ByteArray, parts: Map<String, ByteArray>, now: Instant) = db.withWriteTransaction {
        dao.put(PackEntity(version, signed, now.toEpochMilli()))
        parts.forEach { (sha256, content) -> dao.putPart(PackPartEntity(sha256, content)) }
    }

    suspend fun delete(version: Long) {
        dao.delete(version)
    }

    /** Keeps the packs of [versions] and the parts of [hashes], and nothing else. */
    suspend fun keepOnly(versions: List<Long>, hashes: Set<String>) = db.withWriteTransaction {
        dao.deleteAllExcept(versions)
        dao.deletePartsExcept(hashes)
    }

    private companion object {
        const val PIECE = 1024 * 1024
    }
}

/** Small phone state: the active pack, what of it was followed up, the last daily sync. */
class SyncStateRepository(private val db: AppDatabase) {
    private val dao = db.syncStateDao()

    /** The version of the active pack; 0 before the first is active. */
    suspend fun packVersion(): Long = dao.get(KEY_PACK_VERSION)?.toLong() ?: 0L

    suspend fun setPackVersion(version: Long) = dao.put(SyncStateEntity(KEY_PACK_VERSION, version.toString()))

    /** Part name to the hash whose follow-up work is done (data-pack.md section 8). */
    suspend fun packApplied(): Map<String, String> =
        dao.get(KEY_PACK_APPLIED)?.split(',')?.associate { it.substringBefore('=') to it.substringAfter('=') }.orEmpty()

    suspend fun setPackApplied(applied: Map<String, String>) =
        dao.put(SyncStateEntity(KEY_PACK_APPLIED, applied.entries.joinToString(",") { "${it.key}=${it.value}" }))

    suspend fun lastDailySyncAt(): Instant? = dao.get(KEY_LAST_SYNC)?.toLong()?.let(Instant::ofEpochMilli)

    suspend fun setLastDailySyncAt(at: Instant) = dao.put(SyncStateEntity(KEY_LAST_SYNC, at.toEpochMilli().toString()))

    fun observeLastDailySyncAt(): Flow<Instant?> = dao.observe(KEY_LAST_SYNC).map { v -> v?.toLong()?.let(Instant::ofEpochMilli) }

    /** The rules every stored message and the whole inbox have been read by (8.1, "New rules"); null before the first import. Inbox rows not read yet are the cursor's to know. */
    suspend fun readBy(): String? = dao.get(KEY_READ_BY)

    suspend fun setReadBy(rules: String) = dao.put(SyncStateEntity(KEY_READ_BY, rules))

    /** Sender keys a catalog installed here or the bank-sender list (D104) names or once named, of any kind (8.7, "Own reports"). */
    suspend fun listedSenders(): Set<String> = keysOf(dao.get(KEY_LISTED_SENDERS))

    fun observeListedSenders(): Flow<Set<String>> = dao.observe(KEY_LISTED_SENDERS).map(::keysOf)

    suspend fun setListedSenders(keys: Set<String>) = dao.put(SyncStateEntity(KEY_LISTED_SENDERS, keys.sorted().joinToString(",")))

    private fun keysOf(value: String?): Set<String> = value?.split(',')?.filterTo(HashSet()) { it.isNotEmpty() }.orEmpty()

    /**
     * Writes a row of a message's size or more and deletes it again. Throws when the database cannot be written, for
     * example because the disk is full. A row left by a process killed in between is overwritten by the next check.
     */
    suspend fun checkWritable() {
        dao.put(SyncStateEntity(KEY_STORAGE_CHECK, "0".repeat(STORAGE_CHECK_CHARS)))
        check(dao.delete(KEY_STORAGE_CHECK) == 1) { "the storage check row was not stored" }
    }

    companion object {
        const val KEY_STORAGE_CHECK = "storage_check"
        private const val STORAGE_CHECK_CHARS = 8_192
        const val KEY_PACK_VERSION = "pack_version"
        const val KEY_PACK_APPLIED = "pack_applied"
        const val KEY_LAST_SYNC = "last_daily_sync_at"
        const val KEY_READ_BY = "read_by"
        const val KEY_LISTED_SENDERS = "listed_senders"
    }
}

/** SQLite's default bound-parameter limit is high on modern Android, but IN lists are still chunked to be safe. */
private const val SQL_BATCH = 500
