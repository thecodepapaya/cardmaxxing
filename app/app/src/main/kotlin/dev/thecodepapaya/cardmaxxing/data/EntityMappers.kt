package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.model.Abroad
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.EmiConversion
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.FeeCharged
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.MoneyEvent
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.PaymentReceived
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.ReviewResolution
import dev.thecodepapaya.cardmaxxing.core.model.UnprovenAccount
import dev.thecodepapaya.cardmaxxing.core.model.RupeeEstimate
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.TemplateLocalState
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.indiaDate
import dev.thecodepapaya.cardmaxxing.core.model.template.SmsTemplate
import dev.thecodepapaya.cardmaxxing.core.model.template.TemplateStatus
import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Storage conventions (phone-data-model.md section 10): instants as epoch milliseconds, dates as "YYYY-MM-DD",
// money as paise, enums as their @SerialName strings, JSON columns as CoreJson text.

/** Event source column values. */
object EventSourceColumn {
    const val SMS = "sms"
    const val MANUAL = "manual"
}

/** The @SerialName string of an enum value, as stored in text columns. */
fun <E : Enum<E>> KSerializer<E>.dbName(value: E): String = CoreJson.encodeToJsonElement(this, value).jsonPrimitive.content

/** Inverse of [dbName]. Throws on a value no constant has. */
fun <E : Enum<E>> KSerializer<E>.fromDb(name: String): E = CoreJson.decodeFromJsonElement(this, JsonPrimitive(name))

internal fun Instant.toDb(): Long = toEpochMilli()

internal fun Long.toInstant(): Instant = Instant.ofEpochMilli(this)

internal fun LocalDate.toDb(): String = toString()

internal fun String.toLocalDate(): LocalDate = LocalDate.parse(this)

// ------------------------------------------------------------------ instruments

fun Instrument.toEntity(): InstrumentEntity = InstrumentEntity(
    id = id.value,
    kind = InstrumentKind.serializer().dbName(kind),
    issuerId = issuerId,
    last4 = last4,
    productId = productId,
    nickname = nickname,
    discoveredAt = discoveredAt.toDb(),
    discoveredFrom = discoveredFrom?.value,
    cardSince = cardSince?.toDb(),
    statementDayOverride = statementDayOverride,
    archived = archived,
    cardName = cardName,
    network = network?.let { Network.serializer().dbName(it) },
    unlisted = unlisted,
    creditLimit = creditLimit?.value,
    dueDayOverride = dueDayOverride,
    declinedProductIds = CoreJson.encodeToString(StringList, declinedProductIds),
    countedSenders = CoreJson.encodeToString(StringList, countedSenders),
    movedFrom = CoreJson.encodeToString(StringList, movedFrom),
    providerName = providerName,
    accountKind = accountKind?.let { AccountKind.serializer().dbName(it) },
    abroad = abroad?.let { CoreJson.encodeToString(Abroad.serializer(), it) },
)

fun InstrumentEntity.toModel(): Instrument = Instrument(
    id = InstrumentId(id),
    kind = InstrumentKind.serializer().fromDb(kind),
    issuerId = issuerId,
    last4 = last4,
    productId = productId,
    nickname = nickname,
    discoveredAt = discoveredAt.toInstant(),
    discoveredFrom = discoveredFrom?.let(::RawSmsId),
    cardSince = cardSince?.toLocalDate(),
    statementDayOverride = statementDayOverride,
    archived = archived,
    cardName = cardName,
    network = network?.let { Network.serializer().fromDb(it) },
    unlisted = unlisted,
    creditLimit = creditLimit?.let(::Paise),
    dueDayOverride = dueDayOverride,
    declinedProductIds = CoreJson.decodeFromString(StringList, declinedProductIds),
    countedSenders = CoreJson.decodeFromString(StringList, countedSenders),
    movedFrom = CoreJson.decodeFromString(StringList, movedFrom),
    providerName = providerName,
    accountKind = accountKind?.let { AccountKind.serializer().fromDb(it) },
    abroad = abroad?.let { CoreJson.decodeFromString(Abroad.serializer(), it) },
)

/** The declined_product_ids, counted_senders and moved_from columns: a JSON array of strings. */
private val StringList = ListSerializer(String.serializer())

// ------------------------------------------------------------------ raw SMS

fun RawSms.toEntity(): RawSmsEntity = RawSmsEntity(
    id = id.value,
    senderHeader = senderHeader,
    senderKey = senderKey,
    receivedAt = receivedAt.toDb(),
    body = body,
    status = ParseStatus.serializer().dbName(status),
    parsedBy = parsedBy?.let { ParsedBy.serializer().dbName(it) },
    templateId = templateId,
    parserPipeline = parserVersion?.pipeline,
    parserTemplateSet = parserVersion?.templateSet,
    lastParsedAt = lastParsedAt?.toDb(),
)

fun RawSmsEntity.toModel(): RawSms = RawSms(
    id = RawSmsId(id),
    senderHeader = senderHeader,
    senderKey = senderKey,
    receivedAt = receivedAt.toInstant(),
    body = body,
    status = ParseStatus.serializer().fromDb(status),
    parsedBy = parsedBy?.let { ParsedBy.serializer().fromDb(it) },
    templateId = templateId,
    parserVersion = if (parserPipeline != null && parserTemplateSet != null) {
        ParserVersion(parserPipeline, parserTemplateSet)
    } else {
        null
    },
    lastParsedAt = lastParsedAt?.toInstant(),
)

// ------------------------------------------------------------------ events and manual entries

fun ManualEntry.toEntity(): ManualEntryEntity = ManualEntryEntity(
    id = id.value,
    createdAt = createdAt.toDb(),
    payloadJson = CoreJson.encodeToString(Event.serializer(), event),
)

fun ManualEntryEntity.toModel(): ManualEntry = ManualEntry(
    id = EventId(id),
    createdAt = createdAt.toInstant(),
    event = CoreJson.decodeFromString(Event.serializer(), payloadJson),
)

/** The "type" discriminator CoreJson writes for this event, e.g. "spend" or "benefit_usage_logged". */
fun Event.typeName(): String =
    CoreJson.encodeToJsonElement(Event.serializer(), this).jsonObject.getValue(CoreJson.configuration.classDiscriminator)
        .jsonPrimitive.content

/** The EventType of an SMS-derived event; null for BenefitUsageLogged, which no SMS produces. */
fun Event.eventTypeOrNull(): EventType? = runCatching { EventType.serializer().fromDb(typeName()) }.getOrNull()

fun Event.toEntity(duplicateOf: EventId? = null): EventEntity {
    val payload = CoreJson.encodeToJsonElement(Event.serializer(), this)
    val src = source
    val unconverted = (this as? MoneyEvent)?.foreign?.takeIf { it.rupees == null }
    return EventEntity(
        id = id.value,
        instrumentId = instrumentId.value,
        type = payload.jsonObject.getValue(CoreJson.configuration.classDiscriminator).jsonPrimitive.content,
        occurredAt = occurredAt.toDb(),
        localDate = occurredAt.indiaDate().toDb(),
        source = if (src is EventSource.Sms) EventSourceColumn.SMS else EventSourceColumn.MANUAL,
        rawSmsId = (src as? EventSource.Sms)?.rawSmsId?.value,
        amount = unconverted?.hundredths ?: amountOrNull()?.value,
        currency = unconverted?.currency ?: amountOrNull()?.let { "INR" },
        rail = railNameOrNull(),
        upiRef = when (this) {
            is Spend -> upiRef
            is Refund -> upiRef
            else -> null
        },
        duplicateOf = duplicateOf?.value,
        payloadJson = CoreJson.encodeToString(Event.serializer(), this),
    )
}

/** What this event's estimate was made with; null when it carries none. */
fun MoneyEvent.toEstimateEntity(): RupeeEstimateEntity? = foreign?.estimate?.let {
    RupeeEstimateEntity(id.value, foreign!!.currency, it.rateMicros, it.rateOn.toDb(), it.markupBp, it.markupAssumed)
}

fun RupeeEstimateEntity.toModel(): RupeeEstimate = RupeeEstimate(rateMicros, LocalDate.parse(rateOn), markupBp, markupAssumed)

fun EventEntity.toModel(): Event = CoreJson.decodeFromString(Event.serializer(), payloadJson)

private fun Event.amountOrNull(): Paise? = when (this) {
    is Spend -> amount
    is Refund -> amount
    is PaymentReceived -> amount
    is FeeCharged -> amount
    is EmiConversion -> amount
    else -> null
}

private fun Event.railNameOrNull(): String? {
    val rail = when (this) {
        is Spend -> rail
        is Refund -> rail
        is PaymentReceived -> rail
        else -> null
    } ?: return null
    return dev.thecodepapaya.cardmaxxing.core.model.Rail.serializer().dbName(rail)
}

// ------------------------------------------------------------------ templates

fun SmsTemplate.toEntity(): TemplateEntity = TemplateEntity(
    id = id,
    version = version,
    status = TemplateStatus.serializer().dbName(status),
    priority = priority,
    eventType = EventType.serializer().dbName(eventType),
    templateJson = CoreJson.encodeToString(SmsTemplate.serializer(), this),
)

fun SmsTemplate.senderEntities(): List<TemplateSenderEntity> =
    senders.distinct().map { TemplateSenderEntity(templateId = id, senderKey = it) }

fun TemplateEntity.toModel(): SmsTemplate = CoreJson.decodeFromString(SmsTemplate.serializer(), templateJson)

fun TemplateLocalState.toEntity(): TemplateStateEntity = TemplateStateEntity(
    templateId = templateId,
    firstSeenAt = firstSeenAt.toDb(),
    lastMatchedAt = lastMatchedAt?.toDb(),
)

fun TemplateStateEntity.toModel(): TemplateLocalState = TemplateLocalState(
    templateId = templateId,
    firstSeenAt = firstSeenAt.toInstant(),
    lastMatchedAt = lastMatchedAt?.toInstant(),
)

// ------------------------------------------------------------------ review queue

fun ReviewItem.toEntity(): ReviewItemEntity = ReviewItemEntity(
    rawSmsId = rawSmsId.value,
    reason = ReviewReason.serializer().dbName(reason),
    detectedType = detectedType?.let { EventType.serializer().dbName(it) },
    createdAt = createdAt.toDb(),
    attempts = attempts,
    resolvedAt = resolvedAt?.toDb(),
    resolution = resolution?.let { ReviewResolution.serializer().dbName(it) },
    accountIssuerId = account?.issuerId,
    accountEnding = account?.ending,
)

fun ReviewItemEntity.toModel(): ReviewItem = ReviewItem(
    rawSmsId = RawSmsId(rawSmsId),
    reason = ReviewReason.serializer().fromDb(reason),
    detectedType = detectedType?.let { EventType.serializer().fromDb(it) },
    createdAt = createdAt.toInstant(),
    attempts = attempts,
    resolvedAt = resolvedAt?.toInstant(),
    resolution = resolution?.let { ReviewResolution.serializer().fromDb(it) },
    account = accountIssuerId?.let { issuer -> accountEnding?.let { UnprovenAccount(issuer, it) } },
)

// ------------------------------------------------------------------ caches

fun BalanceAnchor.toEntity(): BalanceAnchorEntity = BalanceAnchorEntity(
    instrumentId = instrumentId.value,
    kind = BalanceKind.serializer().dbName(kind),
    amount = amount.value,
    observedAt = observedAt.toDb(),
    sourceEventId = sourceEventId.value,
)

fun BalanceAnchorEntity.toModel(): BalanceAnchor = BalanceAnchor(
    instrumentId = InstrumentId(instrumentId),
    kind = BalanceKind.serializer().fromDb(kind),
    amount = Paise(amount),
    observedAt = observedAt.toInstant(),
    sourceEventId = EventId(sourceEventId),
)

fun BillingCycleEstimate.toEntity(computedAt: Instant): BillingCycleEstimateEntity = BillingCycleEstimateEntity(
    instrumentId = instrumentId.value,
    statementDay = statementDay,
    method = BillingCycleMethod.serializer().dbName(method),
    confidence = confidence,
    supportingObservations = supportingObservations,
    totalObservations = totalObservations,
    graceDays = graceDays,
    nextStatementDate = nextStatementDate?.toDb(),
    nextDueDate = nextDueDate?.toDb(),
    computedAt = computedAt.toDb(),
)

fun BillingCycleEstimateEntity.toModel(): BillingCycleEstimate = BillingCycleEstimate(
    instrumentId = InstrumentId(instrumentId),
    statementDay = statementDay,
    method = BillingCycleMethod.serializer().fromDb(method),
    confidence = confidence,
    supportingObservations = supportingObservations,
    totalObservations = totalObservations,
    graceDays = graceDays,
    nextStatementDate = nextStatementDate?.toLocalDate(),
    nextDueDate = nextDueDate?.toLocalDate(),
)
