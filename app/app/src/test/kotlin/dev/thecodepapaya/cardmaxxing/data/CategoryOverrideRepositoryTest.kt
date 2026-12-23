package dev.thecodepapaya.cardmaxxing.data

import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import android.content.ContextWrapper
import dev.thecodepapaya.cardmaxxing.data.repository.CategoryOverrideRepository
import dev.thecodepapaya.cardmaxxing.sms.CatalogMerchants
import dev.thecodepapaya.cardmaxxing.ui.preview.FakeData
import dev.thecodepapaya.cardmaxxing.ui.source.CatalogMerchantCategories
import dev.thecodepapaya.cardmaxxing.core.merchant.CategoryOverride
import dev.thecodepapaya.cardmaxxing.core.model.Event
import dev.thecodepapaya.cardmaxxing.core.model.EventId
import dev.thecodepapaya.cardmaxxing.core.model.EventSource
import dev.thecodepapaya.cardmaxxing.core.model.ManualEntry
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ParserVersion
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.model.Refund
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Merchant category corrections over the real schema (in-memory SQLite; synthetic merchants only). */
class CategoryOverrideRepositoryTest {
    private val db = TestDatabase.open()
    private val data = DataModule(db)
    private val clock = Clock.fixed(FakeData.NOW, ZoneOffset.UTC)
    private val scope = CoroutineScope(Dispatchers.IO)
    private val pv = ParserVersion(1, 120)

    /** The categoriser keys merchants the way the event factory does. */
    private val keyer = CatalogMerchants().apply { update(FakeData.catalog) }
    private val kettle = keyer.keyFor("BLUE KETTLE CAFE")!!
    private val mart = keyer.keyFor("CORNER MART")!!

    private fun src(n: Int) = EventSource.Sms(RawSmsId("%064x".format(n)), pv)
    private fun at(s: String) = Instant.parse(s)

    private fun spend(id: String, n: Int, key: String, category: String?) =
        Spend(EventId(id), FakeData.AURORA, at("2026-12-08T13:12:00Z"), src(n), Paise(10_000), Rail.CARD, key.uppercase(), key, category, null, null)

    private fun refund(id: String, n: Int, key: String, category: String?) =
        Refund(EventId(id), FakeData.AURORA, at("2026-12-09T13:12:00Z"), src(n), Paise(5_000), Rail.CARD, key.uppercase(), key, category, null, null, false, null)

    private suspend fun store(events: List<Event>) {
        FakeData.instruments.forEach { data.instruments.save(it) }
        events.groupBy { (it.source as EventSource.Sms).rawSmsId }.forEach { (raw, list) -> data.events.replaceForRawSms(raw, list) }
    }

    @After
    fun close() = db.close()

    @Test
    fun savingACorrectionRecategorisesThatMerchantsStoredSpendsAndRefundsOnly() = runBlocking {
        store(
            listOf(
                spend("sms:k1:0", 1, kettle, "dining"),
                spend("sms:k2:0", 2, kettle, null),
                refund("sms:k3:0", 3, kettle, "dining"),
                spend("sms:m1:0", 4, mart, "groceries"),
            ),
        )
        data.events.markDuplicates(mapOf(EventId("sms:k2:0") to EventId("sms:k1:0")))
        val manual = spend("manual:1", 9, kettle, "dining").copy(id = EventId("manual:1"), source = EventSource.Manual)
        data.events.saveManual(ManualEntry(manual.id, at("2026-12-10T00:00:00Z"), manual))

        val repo = CategoryOverrideRepository(db, scope, clock)
        val changed = repo.save(CategoryOverride(kettle, "groceries"))

        assertEquals(3, changed)
        val byId = data.events.getAll().associateBy { it.id.value }
        assertEquals("groceries", (byId.getValue("sms:k1:0") as Spend).category)
        assertEquals("groceries", (byId.getValue("sms:k2:0") as Spend).category)
        assertEquals("groceries", (byId.getValue("sms:k3:0") as Refund).category)
        assertEquals("groceries", (byId.getValue("sms:m1:0") as Spend).category)
        // Another merchant, and the user's own manual record, are untouched.
        assertEquals("dining", (byId.getValue("manual:1") as Spend).category)
        // The UPI duplicate mark survives the rewrite: k2 is still not counted.
        assertEquals(listOf("sms:k1:0", "sms:k3:0", "sms:m1:0", "manual:1").sorted(), data.events.getCounted().map { it.id.value }.sorted())

        // "No category" is a correction too.
        assertEquals(3, repo.save(CategoryOverride(kettle, null)))
        assertNull((data.events.getAll().first { it.id.value == "sms:k1:0" } as Spend).category)
    }

    @Test
    fun aCorrectionSurvivesARestartAndAppliesToLaterEventsOfTheMerchant() = runBlocking {
        CategoryOverrideRepository(db, scope, clock).save(CategoryOverride(kettle, "travel"))

        // A new process: a fresh repository over the same database.
        val reopened = CategoryOverrideRepository(db, scope, clock)
        assertNull("nothing is read until load()", reopened.get(kettle))
        reopened.load()
        assertEquals(CategoryOverride(kettle, "travel"), reopened.get(kettle))

        val merchants = CatalogMerchants(reopened).apply { update(FakeData.catalog) }
        assertEquals("travel", merchants.normaliser.category(merchants.keyFor("Blue Kettle Cafe"), null))
        assertEquals(merchants.normaliser.category(mart, null), CatalogMerchants().apply { update(FakeData.catalog) }.normaliser.category(mart, null))
    }

    @Test
    fun thePortsSynchronousPutPersistsInTheBackground() = runBlocking {
        store(listOf(spend("sms:k1:0", 1, kettle, "dining")))
        coroutineScope {
            val repo = CategoryOverrideRepository(db, this, clock)
            repo.load()
            repo.put(CategoryOverride(kettle, "travel"))
            assertEquals("visible to the categoriser at once", "travel", repo.get(kettle)?.category)
        }
        assertEquals(listOf(CategoryOverride(kettle, "travel")), CategoryOverrideRepository(db, scope, clock).apply { load() }.all())
        assertEquals("travel", (data.events.getAll().single() as Spend).category)
    }

    @Test
    fun aCorrectionMadeBeforeLoadIsNotOverwrittenByTheStoredOne() = runBlocking {
        CategoryOverrideRepository(db, scope, clock).save(CategoryOverride(kettle, "travel"))
        coroutineScope {
            val repo = CategoryOverrideRepository(db, this, clock)
            repo.put(CategoryOverride(kettle, "dining"))
            repo.load()
            assertEquals("dining", repo.get(kettle)?.category)
        }
    }

    @Test
    fun theUiCorrectionChecksTheCategoryAgainstTheInstalledCatalog() = runBlocking {
        store(listOf(spend("sms:k1:0", 1, kettle, null)))
        val repo = CategoryOverrideRepository(db, scope, clock)
        val merchants = CatalogMerchants(repo)
        val ui = CatalogMerchantCategories(merchants, repo) { FakeData.catalog }

        try {
            ui.setCategory(kettle, "not-a-category")
            fail("unknown category accepted")
        } catch (expected: IllegalArgumentException) {
        }
        assertTrue(repo.all().isEmpty())

        assertEquals(1, ui.setCategory("BLUE KETTLE CAFE", "dining"))
        assertEquals("dining", (data.events.getAll().single() as Spend).category)
        // The categoriser was moved onto the catalog, so the next message of the merchant gets the correction.
        assertEquals("dining", merchants.normaliser.category(kettle, null))

        try {
            CatalogMerchantCategories(merchants, repo) { null }.setCategory(kettle, "dining")
            fail("accepted without a catalog")
        } catch (expected: IllegalStateException) {
        }
    }

    @Test
    fun version1DatabasesMigrateWithTheirDataKept() = runBlocking {
        val file = File.createTempFile("cardmaxxing-migration", ".db").also { it.delete() }
        try {
            fun build(migrate: Boolean) = Room.databaseBuilder(ContextWrapper(null), AppDatabase::class.java, file.absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(Dispatchers.IO)
                .apply { if (migrate) addMigrations(*AppDatabase.MIGRATIONS) }
                .build()

            // Make a version 1 file: today's schema without the new table, user_version 1.
            build(migrate = false).also { v2 ->
                DataModule(v2).syncState.setCatalogVersion(42)
                v2.close()
            }
            BundledSQLiteDriver().open(file.absolutePath).also { c ->
                c.execSQL("DROP TABLE category_overrides")
                c.execSQL("PRAGMA user_version = 1")
                c.close()
            }

            // Room validates the migrated schema against the entities, so a wrong CREATE statement fails here.
            val migrated = build(migrate = true)
            val m = DataModule(migrated)
            assertEquals(42L, m.syncState.catalogVersion())
            CategoryOverrideRepository(migrated, scope, clock).save(CategoryOverride(kettle, "dining"))
            assertEquals(1, migrated.categoryOverrideDao().getAll().size)
            migrated.close()
        } finally {
            file.delete()
            File(file.absolutePath + "-wal").delete()
            File(file.absolutePath + "-shm").delete()
        }
    }
}
