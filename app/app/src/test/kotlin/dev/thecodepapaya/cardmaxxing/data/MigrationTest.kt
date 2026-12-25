package dev.thecodepapaya.cardmaxxing.data

import android.content.ContextWrapper
import androidx.room3.Room
import androidx.room3.migration.Migration
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import dev.thecodepapaya.cardmaxxing.core.model.BalanceAnchor
import dev.thecodepapaya.cardmaxxing.core.model.BalanceKind
import dev.thecodepapaya.cardmaxxing.core.model.BenefitType
import dev.thecodepapaya.cardmaxxing.core.model.BenefitUsageLogged
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleEstimate
import dev.thecodepapaya.cardmaxxing.core.model.BillingCycleMethod
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.Instrument
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentId
import dev.thecodepapaya.cardmaxxing.core.model.InstrumentKind
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.ReviewItem
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SignatureEnvelope
import dev.thecodepapaya.cardmaxxing.sms.spendTemplate
import java.io.File
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An upgrade from the released app (database version 2, [SchemaV2]) keeps every row as it was. The old database is
 * written with plain SQL, as the old app left it, then opened by today's [AppDatabase] with [AppDatabase.MIGRATIONS];
 * Room compares the migrated schema with the entities when it opens, so a wrong migration fails here.
 * The bundled SQLite driver stands in for SQLCipher, which needs a device. Synthetic data only.
 */
class MigrationTest {
    private val file = File.createTempFile("cardmaxxing-migration", ".db").also { it.delete() }
    private val t0 = Instant.parse("2026-12-20T09:15:00Z")
    private val pv = ParserVersion(1, 11)

    private val credit = Instrument(
        InstrumentId("inst-credit"), InstrumentKind.CREDIT_CARD, "northwind", "4821", "northwind-gold", "Gold",
        t0, RawSmsId("raw-1"), LocalDate.of(2024, 2, 29), 12, false,
    )

    /** Written before issuer keys existed: the issuer stays null. */
    private val noIssuer = Instrument(
        InstrumentId("inst-no-issuer"), InstrumentKind.DEBIT_CARD, null, "0042", null, null, t0.plusSeconds(60), null, null, null, true,
    )
    private val account = Instrument(
        InstrumentId("inst-account"), InstrumentKind.BANK_ACCOUNT, "tidewater", "123456", null, null, t0.plusSeconds(120), RawSmsId("raw-1"), null, null, false,
    )
    private val rawSms = RawSms(
        RawSmsId("raw-1"), "AD-NWBANK-S", "NWBANK", t0, "Spent Rs.10.00 on Northwind Credit Card XX4821 at ACME STORE.",
        ParseStatus.PARSED, ParsedBy.TEMPLATE, "nwbank-cc-spend-v1", pv, t0,
    )
    private val queued = rawSms.copy(id = RawSmsId("raw-2"), status = ParseStatus.IN_REVIEW, parsedBy = null, templateId = null, parserVersion = null, lastParsedAt = null)
    private val spend = Spend(
        EventId("sms:raw-1:0"), credit.id, t0, EventSource.Sms(rawSms.id, pv), Paise(1_000), Rail.CARD, "ACME STORE", "acme store", "shopping", null, null,
    )
    private val manual = ManualEntry(
        EventId("manual-1"), t0, BenefitUsageLogged(EventId("manual-1"), credit.id, t0, EventSource.Manual, BenefitType.DOMESTIC_AIRPORT_LOUNGE, 1),
    )
    private val review = ReviewItem(queued.id, ReviewReason.INSTRUMENT_UNKNOWN, null, t0, 1, null, null)
    private val anchor = BalanceAnchor(credit.id, BalanceKind.AVAILABLE_CREDIT_LIMIT, Paise(90_000), t0, spend.id)
    private val estimate = BillingCycleEstimate(credit.id, 12, BillingCycleMethod.USER_OVERRIDE, 1.0, 0, 0, 20, LocalDate.of(2027, 1, 12), LocalDate.of(2027, 2, 1))

    @After
    fun cleanUp() {
        listOf("", "-wal", "-shm", "-journal").forEach { File(file.absolutePath + it).delete() }
    }

    @Test
    fun version2DataIsKeptExactlyAndTheNewColumnsTakeTheirDefaults() {
        val before = raw { c ->
            writeVersion2(c)
            SchemaV2.TABLES.associateWith { dump(c, it, columns(c, it)) }
        }
        assertTrue("the old database has rows in every table", before.values.all { it.rows.isNotEmpty() })

        val db = open()
        val data = DataModule(db)
        runBlocking {
            // Every instrument keeps its id and issuer key (a null one too) and reads back with nothing new set.
            assertEquals(listOf(credit, account, noIssuer), data.instruments.getAll())
            assertEquals(listOf(rawSms, queued), data.rawSms.getAll())
            assertEquals(listOf(manual.event, spend).sortedBy { it.id.value }, data.events.getAll().sortedBy { it.id.value })
            assertEquals(listOf(manual), data.events.manualEntries())
            assertEquals(listOf(review), data.reviewQueue.open())
            assertEquals(listOf(anchor), data.derivedCaches.anchors())
            assertEquals(listOf(estimate), data.derivedCaches.billingCycles())
            assertEquals(7L, data.syncState.catalogVersion())
            assertEquals(3L, data.catalog.active()?.version)
            assertEquals("nwbank-cc-spend-v1", db.templateDao().getAll().single().id)
            assertEquals(1, spendTemplate().senders.sumOf { db.templateDao().forSender(it).size })
            assertEquals("travel", db.categoryOverrideDao().get("acme store")?.category)

            // The new table is there and empty, and the new columns can be written.
            assertEquals(emptySet<String>(), data.learnedSenders.keys())
            assertTrue(data.learnedSenders.learn("ZZTEST", t0))
            val named = data.instruments.update(noIssuer.id) { it.copy(bankName = "Meridian", declinedProductIds = listOf("p-1"), countedSenders = listOf("ZZTEST")) }
            assertEquals(named, data.instruments.get(noIssuer.id))
        }
        db.close()

        raw { c ->
            assertEquals(AppDatabase.MIGRATIONS.last().endVersion.toLong(), scalar(c, "PRAGMA user_version"))
            // Column for column, the rows the old app wrote are byte for byte what they were.
            val oldColumns = before.getValue("instruments").columns
            SchemaV2.TABLES.forEach { table ->
                val was = before.getValue(table)
                // One instrument was edited above, after the migration; every other row of every table is compared.
                val where = if (table == "instruments") "id != 'inst-no-issuer'" else "1"
                val expected = if (table == "instruments") was.rows.filter { it[0] != "inst-no-issuer" } else was.rows
                assertEquals(table, expected, dump(c, table, was.columns, where).rows)
            }
            assertEquals(listOf<Any?>("inst-no-issuer", "debit_card", null), dump(c, "instruments", listOf("id", "kind", "issuer_id"), "id = 'inst-no-issuer'").rows.single())
            val added = listOf("bank_name", "card_name", "network", "unlisted", "credit_limit", "due_day_override", "declined_product_ids", "counted_senders")
            assertEquals(oldColumns + added, columns(c, "instruments"))
            val defaults = listOf<Any?>(null, null, null, 0L, null, null, "[]", "[]")
            assertEquals(listOf(defaults, defaults), dump(c, "instruments", added, where = "id != 'inst-no-issuer'").rows)
        }
    }

    @Test
    fun aVersion1DatabaseGoesThroughBothMigrations() {
        raw { c ->
            writeVersion2(c)
            c.execSQL("DROP TABLE category_overrides")
            c.execSQL("PRAGMA user_version = 1")
        }
        val db = open()
        runBlocking {
            assertEquals(listOf(credit, account, noIssuer), DataModule(db).instruments.getAll())
            assertNull(db.categoryOverrideDao().get("acme store"))
            assertTrue(DataModule(db).learnedSenders.learn("ZZTEST", t0))
            assertFalse(DataModule(db).learnedSenders.learn("ZZTEST", t0))
        }
        db.close()
    }

    /** The control: without the migration the old file is refused, so the tests above do prove the migration ran. */
    @Test
    fun withoutTheMigrationAVersion2DatabaseDoesNotOpen() {
        raw { c -> writeVersion2(c) }
        val db = open(migrations = arrayOf(AppDatabase.MIGRATION_1_2))
        assertTrue(runCatching { runBlocking { db.instrumentDao().getAll() } }.isFailure)
        db.close()
    }

    @Test
    fun aNewDatabaseHasTheSameInstrumentDefaultsAsAMigratedOne() {
        val db = open()
        runBlocking { DataModule(db).instruments.insert(credit) }
        db.close()
        raw { c ->
            c.execSQL(
                "INSERT INTO instruments (id, kind, issuer_id, last4, discovered_at, archived) " +
                    "VALUES ('inst-sql', 'debit_card', 'sender:ZZTEST', '0042', 1, 0)",
            )
            assertEquals(listOf(listOf<Any?>(0L, "[]")), dump(c, "instruments", listOf("unlisted", "declined_product_ids"), where = "id = 'inst-sql'").rows)
        }
    }

    private fun open(migrations: Array<Migration> = AppDatabase.MIGRATIONS): AppDatabase =
        Room.databaseBuilder(ContextWrapper(null), AppDatabase::class.java, file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(*migrations)
            .build()

    private fun <T> raw(block: (SQLiteConnection) -> T): T {
        val connection = BundledSQLiteDriver().open(file.absolutePath)
        try {
            return block(connection)
        } finally {
            connection.close()
        }
    }

    /** A version 2 database as the released app leaves it, with at least one row in every table. */
    private fun writeVersion2(c: SQLiteConnection) {
        SchemaV2.STATEMENTS.forEach { c.execSQL(it) }
        c.execSQL("PRAGMA user_version = ${SchemaV2.VERSION}")
        listOf(credit, noIssuer, account).forEach { i ->
            val e = i.toEntity()
            insert(
                c, "instruments",
                "id" to e.id, "kind" to e.kind, "issuer_id" to e.issuerId, "last4" to e.last4, "product_id" to e.productId,
                "nickname" to e.nickname, "discovered_at" to e.discoveredAt, "discovered_from" to e.discoveredFrom,
                "card_since" to e.cardSince, "statement_day_override" to e.statementDayOverride?.toLong(),
                "archived" to if (e.archived) 1L else 0L,
            )
        }
        listOf(rawSms, queued).forEach { s ->
            val e = s.toEntity()
            insert(
                c, "raw_sms",
                "id" to e.id, "sender_header" to e.senderHeader, "sender_key" to e.senderKey, "received_at" to e.receivedAt,
                "body" to e.body, "status" to e.status, "parsed_by" to e.parsedBy, "template_id" to e.templateId,
                "parser_pipeline" to e.parserPipeline?.toLong(), "parser_template_set" to e.parserTemplateSet,
                "last_parsed_at" to e.lastParsedAt,
            )
        }
        manual.toEntity().let { e -> insert(c, "manual_entries", "id" to e.id, "created_at" to e.createdAt, "payload_json" to e.payloadJson) }
        listOf(spend.toEntity(), manual.event.toEntity()).forEach { e ->
            insert(
                c, "events",
                "id" to e.id, "instrument_id" to e.instrumentId, "type" to e.type, "occurred_at" to e.occurredAt,
                "local_date" to e.localDate, "source" to e.source, "raw_sms_id" to e.rawSmsId, "amount" to e.amount,
                "rail" to e.rail, "upi_ref" to e.upiRef, "duplicate_of" to e.duplicateOf, "payload_json" to e.payloadJson,
            )
        }
        spendTemplate().let { t ->
            val e = t.toEntity()
            insert(
                c, "templates",
                "id" to e.id, "version" to e.version, "status" to e.status, "priority" to e.priority.toLong(),
                "event_type" to e.eventType, "template_json" to e.templateJson,
            )
            t.senderEntities().forEach { insert(c, "template_senders", "template_id" to it.templateId, "sender_key" to it.senderKey) }
            insert(c, "template_state", "template_id" to e.id, "first_seen_at" to t0.toEpochMilli(), "last_matched_at" to null)
        }
        review.toEntity().let { e ->
            insert(
                c, "review_queue",
                "raw_sms_id" to e.rawSmsId, "reason" to e.reason, "detected_type" to e.detectedType, "created_at" to e.createdAt,
                "attempts" to e.attempts.toLong(), "resolved_at" to e.resolvedAt, "resolution" to e.resolution,
            )
        }
        anchor.toEntity().let { e ->
            insert(
                c, "balance_anchors",
                "instrument_id" to e.instrumentId, "kind" to e.kind, "amount" to e.amount, "observed_at" to e.observedAt,
                "source_event_id" to e.sourceEventId,
            )
        }
        estimate.toEntity(t0).let { e ->
            insert(
                c, "billing_cycle_estimates",
                "instrument_id" to e.instrumentId, "statement_day" to e.statementDay?.toLong(), "method" to e.method,
                "confidence" to e.confidence, "supporting_observations" to e.supportingObservations.toLong(),
                "total_observations" to e.totalObservations.toLong(), "grace_days" to e.graceDays?.toLong(),
                "next_statement_date" to e.nextStatementDate, "next_due_date" to e.nextDueDate, "computed_at" to e.computedAt,
            )
        }
        insert(
            c, "catalog_snapshots",
            "version" to 3L, "content" to byteArrayOf(1, 2, 3),
            "envelope_json" to SignatureEnvelope(1, "ed25519", "test-key", 3, 3, "0".repeat(64), "AAAA").toJson(),
            "installed_at" to t0.toEpochMilli(), "active" to 1L,
        )
        insert(c, "sync_state", "key" to "catalog_version", "value" to "7")
        insert(c, "category_overrides", "merchant_key" to "acme store", "category" to "travel", "updated_at" to t0.toEpochMilli())
    }

    private fun insert(c: SQLiteConnection, table: String, vararg values: Pair<String, Any?>) {
        val sql = "INSERT INTO `$table` (${values.joinToString { "`${it.first}`" }}) VALUES (${values.joinToString { "?" }})"
        val statement = c.prepare(sql)
        try {
            values.forEachIndexed { i, (_, v) ->
                when (v) {
                    null -> statement.bindNull(i + 1)
                    is Long -> statement.bindLong(i + 1, v)
                    is Double -> statement.bindDouble(i + 1, v)
                    is String -> statement.bindText(i + 1, v)
                    is ByteArray -> statement.bindBlob(i + 1, v)
                    else -> error("unsupported value for ${values[i].first}")
                }
            }
            statement.step()
        } finally {
            statement.close()
        }
    }

    private data class Dump(val columns: List<String>, val rows: List<List<Any?>>)

    private fun columns(c: SQLiteConnection, table: String): List<String> =
        query(c, "SELECT name FROM pragma_table_info('$table') ORDER BY cid").map { it.single() as String }

    private fun dump(c: SQLiteConnection, table: String, columns: List<String>, where: String = "1"): Dump =
        Dump(columns, query(c, "SELECT ${columns.joinToString { "`$it`" }} FROM `$table` WHERE $where ORDER BY rowid"))

    private fun scalar(c: SQLiteConnection, sql: String): Any? = query(c, sql).single().single()

    private fun query(c: SQLiteConnection, sql: String): List<List<Any?>> {
        val statement = c.prepare(sql)
        try {
            val rows = mutableListOf<List<Any?>>()
            while (statement.step()) {
                rows += (0 until statement.getColumnCount()).map { i ->
                    when (statement.getColumnType(i)) {
                        SQLITE_DATA_NULL -> null
                        SQLITE_DATA_INTEGER -> statement.getLong(i)
                        SQLITE_DATA_FLOAT -> statement.getDouble(i)
                        SQLITE_DATA_BLOB -> statement.getBlob(i).toList()
                        else -> statement.getText(i)
                    }
                }
            }
            return rows
        } finally {
            statement.close()
        }
    }
}
