package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey

// Instants are epoch milliseconds (UTC). Dates are ISO "YYYY-MM-DD" strings. Money is paise (Long).
// Enums are stored as their @SerialName strings. JSON columns use CoreJson.

/** USER DATA. Instrument. Survives a rebuild. */
@Entity(
    tableName = "instruments",
    indices = [Index(value = ["issuer_id", "kind", "last4"], unique = true)],
)
data class InstrumentEntity(
    @PrimaryKey val id: String,
    val kind: String,
    @ColumnInfo(name = "issuer_id") val issuerId: String?,
    val last4: String,
    @ColumnInfo(name = "product_id") val productId: String?,
    val nickname: String?,
    @ColumnInfo(name = "discovered_at") val discoveredAt: Long,
    @ColumnInfo(name = "discovered_from") val discoveredFrom: String?,
    @ColumnInfo(name = "card_since") val cardSince: String?,
    @ColumnInfo(name = "statement_day_override") val statementDayOverride: Int?,
    val archived: Boolean,
    @ColumnInfo(name = "card_name") val cardName: String? = null,
    /** Network @SerialName string, or null. */
    val network: String? = null,
    @ColumnInfo(defaultValue = "0") val unlisted: Boolean = false,
    @ColumnInfo(name = "credit_limit") val creditLimit: Long? = null,
    @ColumnInfo(name = "due_day_override") val dueDayOverride: Int? = null,
    /** JSON array of catalog product ids (CoreJson). */
    @ColumnInfo(name = "declined_product_ids", defaultValue = "[]") val declinedProductIds: String = "[]",
    /** JSON array of sender keys (CoreJson). */
    @ColumnInfo(name = "counted_senders", defaultValue = "[]") val countedSenders: String = "[]",
    @ColumnInfo(name = "moved_from", defaultValue = "[]") val movedFrom: String = "[]",
    /** Set exactly on a wallet (P95). */
    @ColumnInfo(name = "provider_name") val providerName: String? = null,
    /** AccountKind @SerialName string, or null. Derived from the messages (P101). */
    @ColumnInfo(name = "account_kind") val accountKind: String? = null,
    /** JSON (CoreJson) of Abroad, or null. Derived from the messages (P104). */
    val abroad: String? = null,
)

/** PHONE STATE. A sender the admission gate let in (8.5). Holds no message text. Survives a rebuild. */
@Entity(tableName = "learned_senders")
data class LearnedSenderEntity(
    /** Normalised sender id (template-format.md 5.1). */
    @PrimaryKey val key: String,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_seen_at") val lastSeenAt: Long,
    @ColumnInfo(name = "message_count") val messageCount: Int,
)

/** SOURCE OF TRUTH. RawSms (D21). */
@Entity(
    tableName = "raw_sms",
    indices = [Index("status"), Index("sender_key"), Index("received_at")],
)
data class RawSmsEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "sender_header") val senderHeader: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
    @ColumnInfo(name = "received_at") val receivedAt: Long,
    val body: String,
    val status: String,
    @ColumnInfo(name = "parsed_by") val parsedBy: String?,
    @ColumnInfo(name = "template_id") val templateId: String?,
    @ColumnInfo(name = "parser_pipeline") val parserPipeline: Int?,
    @ColumnInfo(name = "parser_template_set") val parserTemplateSet: Long?,
    @ColumnInfo(name = "last_parsed_at") val lastParsedAt: Long?,
)

/** USER DATA. ManualEntry; payload is the Event as CoreJson. */
@Entity(tableName = "manual_entries")
data class ManualEntryEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
)

/**
 * DERIVED. Every Event, SMS-derived and manual, in one table. payload_json is the full Event (CoreJson, with "type");
 * the other columns are copies for querying. Rebuilt by deleting rows with source 'sms' and re-parsing raw_sms.
 */
@Entity(
    tableName = "events",
    indices = [
        Index(value = ["instrument_id", "local_date"]),
        Index("type"),
        Index("upi_ref"),
        Index("raw_sms_id"),
    ],
    foreignKeys = [
        ForeignKey(entity = InstrumentEntity::class, parentColumns = ["id"], childColumns = ["instrument_id"]),
    ],
)
data class EventEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "instrument_id") val instrumentId: String,
    val type: String,
    @ColumnInfo(name = "occurred_at") val occurredAt: Long,
    /** India date of occurred_at. */
    @ColumnInfo(name = "local_date") val localDate: String,
    /** 'sms' or 'manual'. */
    val source: String,
    @ColumnInfo(name = "raw_sms_id") val rawSmsId: String?,
    /** Hundredths of [currency]: paise for INR. */
    val amount: Long?,
    /** ISO 4217 code of [amount], null with it; not INR only while no rupee value is known (8.8). */
    val currency: String?,
    val rail: String?,
    @ColumnInfo(name = "upi_ref") val upiRef: String?,
    /** Set when UpiDeduplicator removed this event in favour of another. */
    @ColumnInfo(name = "duplicate_of") val duplicateOf: String?,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
)

/** Template record as received (template.schema.json, stored verbatim) plus indexed copies. */
@Entity(tableName = "templates", indices = [Index("status")])
data class TemplateEntity(
    @PrimaryKey val id: String,
    val version: Long,
    val status: String,
    val priority: Int,
    @ColumnInfo(name = "event_type") val eventType: String,
    @ColumnInfo(name = "template_json") val templateJson: String,
)

/** Senders a template applies to; one row per (template, sender key). Lets the engine load candidates by sender. */
@Entity(
    tableName = "template_senders",
    primaryKeys = ["template_id", "sender_key"],
    indices = [Index("sender_key")],
    foreignKeys = [
        ForeignKey(
            entity = TemplateEntity::class,
            parentColumns = ["id"],
            childColumns = ["template_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TemplateSenderEntity(
    @ColumnInfo(name = "template_id") val templateId: String,
    @ColumnInfo(name = "sender_key") val senderKey: String,
)

/** TemplateLocalState (template-format.md section 10). Kept across upserts of the template record. */
@Entity(tableName = "template_state")
data class TemplateStateEntity(
    @PrimaryKey @ColumnInfo(name = "template_id") val templateId: String,
    @ColumnInfo(name = "first_seen_at") val firstSeenAt: Long,
    @ColumnInfo(name = "last_matched_at") val lastMatchedAt: Long?,
)

/** ReviewItem. One open item per raw SMS. */
@Entity(
    tableName = "review_queue",
    indices = [Index("resolved_at")],
    foreignKeys = [
        ForeignKey(entity = RawSmsEntity::class, parentColumns = ["id"], childColumns = ["raw_sms_id"], onDelete = ForeignKey.CASCADE),
    ],
)
data class ReviewItemEntity(
    @PrimaryKey @ColumnInfo(name = "raw_sms_id") val rawSmsId: String,
    val reason: String,
    @ColumnInfo(name = "detected_type") val detectedType: String?,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    val attempts: Int,
    @ColumnInfo(name = "resolved_at") val resolvedAt: Long?,
    val resolution: String?,
    /** ReviewItem.account, both or neither. */
    @ColumnInfo(name = "account_issuer_id") val accountIssuerId: String?,
    @ColumnInfo(name = "account_ending") val accountEnding: String?,
)

/** DERIVED CACHE. BalanceAnchor per (instrument, kind). */
@Entity(tableName = "balance_anchors", primaryKeys = ["instrument_id", "kind"])
data class BalanceAnchorEntity(
    @ColumnInfo(name = "instrument_id") val instrumentId: String,
    val kind: String,
    val amount: Long,
    @ColumnInfo(name = "observed_at") val observedAt: Long,
    @ColumnInfo(name = "source_event_id") val sourceEventId: String,
)

/** DERIVED CACHE. BillingCycleEstimate per instrument. */
@Entity(tableName = "billing_cycle_estimates")
data class BillingCycleEstimateEntity(
    @PrimaryKey @ColumnInfo(name = "instrument_id") val instrumentId: String,
    @ColumnInfo(name = "statement_day") val statementDay: Int?,
    val method: String,
    val confidence: Double,
    @ColumnInfo(name = "supporting_observations") val supportingObservations: Int,
    @ColumnInfo(name = "total_observations") val totalObservations: Int,
    @ColumnInfo(name = "grace_days") val graceDays: Int?,
    @ColumnInfo(name = "next_statement_date") val nextStatementDate: String?,
    @ColumnInfo(name = "next_due_date") val nextDueDate: String?,
    @ColumnInfo(name = "computed_at") val computedAt: Long,
)

/** The active data pack and the one before it (data-pack.md section 8); none while the bundled pack is active. */
@Entity(tableName = "packs")
data class PackEntity(
    @PrimaryKey val version: Long,
    /** The signed file as downloaded: checked again whenever the pack is loaded. */
    val signed: ByteArray,
    @ColumnInfo(name = "installed_at") val installedAt: Long,
) {
    override fun equals(other: Any?): Boolean = other is PackEntity && other.version == version
    override fun hashCode(): Int = version.hashCode()
}

/** The parts the stored packs name, by hash. Up to 8 MiB each, so they are read in pieces ([PackDao.partPiece]). */
@Entity(tableName = "pack_parts")
data class PackPartEntity(@PrimaryKey val sha256: String, val content: ByteArray) {
    override fun equals(other: Any?): Boolean = other is PackPartEntity && other.sha256 == sha256
    override fun hashCode(): Int = sha256.hashCode()
}

/** Small key/value state: "pack_version", "pack_applied", "last_daily_sync_at", "storage_check" (8.1). */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val key: String,
    val value: String,
)

/**
 * USER DATA. A user's spend-category correction for one merchant key (core-merchant CategoryOverride). A null
 * [category] means the user marked the merchant as uncategorised. Survives a rebuild and catalog updates.
 */
@Entity(tableName = "category_overrides")
data class CategoryOverrideEntity(
    @PrimaryKey @ColumnInfo(name = "merchant_key") val merchantKey: String,
    val category: String?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * What the phone estimated a payment in another currency with (8.8, D113), by event id. Kept when events are rebuilt, so
 * that a message read again gives the same estimate: a newer table of rates would not.
 */
@Entity(tableName = "rupee_estimates")
data class RupeeEstimateEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    /** ISO 4217 code the rate is of. An estimate for another currency than the event's does not count. */
    val currency: String,
    /** Millionths of a rupee for one unit. */
    @ColumnInfo(name = "rate_micros") val rateMicros: Long,
    /** ISO date the rate is of. */
    @ColumnInfo(name = "rate_on") val rateOn: String,
    /** The fee that was added, in basis points. */
    @ColumnInfo(name = "markup_bp") val markupBp: Int,
    /** The catalog stated no fee for the card, so the default was taken. */
    @ColumnInfo(name = "markup_assumed") val markupAssumed: Boolean,
)

/** USER DATA. The rupee value the user typed for a payment in another currency (8.8). Survives a rebuild: event ids follow from the message. */
@Entity(tableName = "rupee_amounts")
data class RupeeAmountEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    /** Paise, above zero. */
    val amount: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * USER DATA. A payment that looked like money moved to the user's own card, account or wallet, and that the user said was a
 * spend (8.2, P98). Survives a rebuild: event ids follow from the message.
 */
@Entity(tableName = "said_spends")
data class SaidSpendEntity(
    @PrimaryKey @ColumnInfo(name = "event_id") val eventId: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

/**
 * USER DATA. The answer to "Is this your account?" (8.7, P105), by issuer key and the ending as printed: [mine] makes a message that
 * proves nothing count as proof, false ends the question. Survives a rebuild.
 */
@Entity(tableName = "account_answers", primaryKeys = ["issuer_id", "ending"])
data class AccountAnswerEntity(
    @ColumnInfo(name = "issuer_id") val issuerId: String,
    val ending: String,
    val mine: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
