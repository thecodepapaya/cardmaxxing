package dev.thecodepapaya.cardmaxxing.core.model

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Network
import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.serialization.CoreJson
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import java.io.File
import java.time.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows

/** phone-data-model.md section 3 (P34, P36): issuer keys, the user's card details, and the transitional sender filter. */
class AnyCardModelTest {
    private val now = Instant.parse("2026-12-01T00:00:00Z")

    private fun card(
        kind: InstrumentKind = InstrumentKind.CREDIT_CARD,
        last4: String = if (kind == InstrumentKind.BANK_ACCOUNT) "556" else "4321",
        issuerId: String? = "northwind",
        productId: String? = null,
        archived: Boolean = false,
    ) = Instrument(InstrumentId("i"), kind, issuerId, last4, productId, null, now, null, null, null, archived)

    // ------------------------------------------------------------ JSON

    private val oldJson =
        """{"id":"i","kind":"credit_card","issuer_id":"northwind","last4":"4321","product_id":null,"nickname":null,""" +
            """"discovered_at":"2026-12-01T00:00:00Z","discovered_from":null,"card_since":null,""" +
            """"statement_day_override":null,"archived":false}"""

    @Test
    fun newFieldsDefaultAndAreAbsentFromJson() {
        val c = card()
        assertNull(c.bankName)
        assertNull(c.cardName)
        assertNull(c.network)
        assertFalse(c.unlisted)
        assertNull(c.creditLimit)
        assertNull(c.dueDayOverride)
        assertEquals(emptyList<String>(), c.declinedProductIds)
        assertEquals(oldJson, CoreJson.encodeToString(Instrument.serializer(), c))
    }

    @Test
    fun jsonWrittenBeforeTheNewFieldsDecodesAndReencodesUnchanged() {
        val decoded = CoreJson.decodeFromString(Instrument.serializer(), oldJson)
        assertEquals(card(), decoded)
        assertEquals(oldJson, CoreJson.encodeToString(Instrument.serializer(), decoded))
    }

    @Test
    fun setFieldsAreWrittenAndReadBack() {
        val c = card(issuerId = IssuerKeys.forTypedBank("Northwind Bank")).copy(
            bankName = "Northwind Bank",
            cardName = "Meridian Gold",
            network = Network.entries.first(),
            unlisted = true,
            creditLimit = Paise(15_000_000),
            dueDayOverride = 5,
            declinedProductIds = listOf("northwind-gold", "northwind-silver"),
        )
        val text = CoreJson.encodeToString(Instrument.serializer(), c)
        val keys = CoreJson.parseToJsonElement(text).jsonObject.keys.toList()
        assertEquals(
            listOf("bank_name", "card_name", "network", "unlisted", "credit_limit", "due_day_override", "declined_product_ids"),
            keys.dropWhile { it != "archived" }.drop(1),
        )
        assertTrue(text.contains("\"issuer_id\":\"user:northwind-bank\""), text)
        assertTrue(text.contains("\"credit_limit\":15000000"), text)
        assertTrue(text.contains("\"declined_product_ids\":[\"northwind-gold\",\"northwind-silver\"]"), text)
        assertEquals(c, CoreJson.decodeFromString(Instrument.serializer(), text))
    }

    @Test
    fun eachNewFieldAloneIsTheOnlyAddedKey() {
        val base = CoreJson.parseToJsonElement(oldJson).jsonObject.keys
        val cases = mapOf(
            "bank_name" to card().copy(bankName = "Tidewater"),
            "card_name" to card().copy(cardName = "Lakeshore One"),
            "network" to card().copy(network = Network.entries.last()),
            "unlisted" to card().copy(unlisted = true),
            "credit_limit" to card().copy(creditLimit = Paise(1)),
            "due_day_override" to card().copy(dueDayOverride = 31),
            "declined_product_ids" to card().copy(declinedProductIds = listOf("p")),
        )
        for ((key, c) in cases) {
            val text = CoreJson.encodeToString(Instrument.serializer(), c)
            assertEquals(base + key, CoreJson.parseToJsonElement(text).jsonObject.keys, key)
            assertEquals(c, CoreJson.decodeFromString(Instrument.serializer(), text), key)
        }
    }

    /**
     * Stricter than FixtureRoundTripTest: the instruments of every benefits fixture re-encode to the same text, key
     * order included, so no new key can appear in JSON written for a card that sets none of the new fields.
     */
    @TestFactory
    fun fixtureInstrumentsReencodeToTheSameText(): List<DynamicTest> {
        val dir = File(requireNotNull(System.getProperty("fixtures.dir")) { "fixtures.dir not set" }).resolve("benefits")
        val files = dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty().sortedBy { it.name }
        assertTrue(files.isNotEmpty(), "no benefits fixtures under $dir")
        return files.map { f ->
            DynamicTest.dynamicTest(f.name) {
                val instruments = CoreJson.parseToJsonElement(f.readText()).jsonObject.getValue("instruments").jsonArray
                for (json in instruments) {
                    val decoded = CoreJson.decodeFromJsonElement(Instrument.serializer(), json)
                    assertEquals(
                        CoreJson.encodeToString(JsonElement.serializer(), json),
                        CoreJson.encodeToString(Instrument.serializer(), decoded),
                    )
                    assertFalse(decoded.unlisted)
                    assertEquals(emptyList<String>(), decoded.declinedProductIds)
                }
            }
        }
    }

    @Test
    fun parsedByStructuralHasItsWireName() {
        assertEquals("\"structural\"", CoreJson.encodeToString(ParsedBy.serializer(), ParsedBy.STRUCTURAL))
        assertEquals(ParsedBy.STRUCTURAL, CoreJson.decodeFromString(ParsedBy.serializer(), "\"structural\""))
        assertEquals(
            listOf("template", "structural", "on_device_llm", "backend_template", "manual"),
            ParsedBy.entries.map { CoreJson.encodeToString(ParsedBy.serializer(), it).trim('"') },
        )
    }

    // ------------------------------------------------------------ init rules

    @Test
    fun dueDayOverrideIsADayOfMonth() {
        card().copy(dueDayOverride = 1)
        card().copy(dueDayOverride = 31)
        card(InstrumentKind.DEBIT_CARD).copy(dueDayOverride = 15)
        assertThrows<IllegalArgumentException> { card().copy(dueDayOverride = 0) }
        assertThrows<IllegalArgumentException> { card().copy(dueDayOverride = 32) }
        assertThrows<IllegalArgumentException> { card().copy(dueDayOverride = -1) }
    }

    @Test
    fun statementDayOverrideIsADayOfMonth() {
        card().copy(statementDayOverride = 1)
        card().copy(statementDayOverride = 31)
        assertThrows<IllegalArgumentException> { card().copy(statementDayOverride = 0) }
        assertThrows<IllegalArgumentException> { card().copy(statementDayOverride = 32) }
    }

    @Test
    fun creditLimitIsPositiveAndForCreditCardsOnly() {
        card().copy(creditLimit = Paise(1))
        assertThrows<IllegalArgumentException> { card().copy(creditLimit = Paise.ZERO) }
        assertThrows<IllegalArgumentException> { card().copy(creditLimit = Paise(-100)) }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.DEBIT_CARD).copy(creditLimit = Paise(100)) }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT).copy(creditLimit = Paise(100)) }
    }

    @Test
    fun unlistedIsForCardsWithNoProduct() {
        card().copy(unlisted = true)
        card(InstrumentKind.DEBIT_CARD).copy(unlisted = true)
        card(archived = true).copy(unlisted = true)
        assertThrows<IllegalArgumentException> { card(productId = "northwind-gold").copy(unlisted = true) }
        assertThrows<IllegalArgumentException> { card().copy(unlisted = true).copy(productId = "northwind-gold") }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT).copy(unlisted = true) }
    }

    @Test
    fun cardNameAndNetworkAreForCardsOnly() {
        card().copy(cardName = "Meridian Gold", network = Network.entries.first())
        card(InstrumentKind.DEBIT_CARD).copy(cardName = "Meridian Debit", network = Network.entries.first())
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT).copy(cardName = "Meridian") }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT).copy(network = Network.entries.first()) }
        // A bank account may still carry the bank the user typed, and a local issuer key.
        card(InstrumentKind.BANK_ACCOUNT, issuerId = IssuerKeys.forSender("NWBANK")).copy(bankName = "Northwind")
    }

    @Test
    fun earlierRulesStillHoldAndAnyIssuerKeyIsAccepted() {
        assertThrows<IllegalArgumentException> { card(last4 = "123") }
        assertThrows<IllegalArgumentException> { card(last4 = "12a4") }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT, last4 = "12") }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT, last4 = "1234567") }
        assertThrows<IllegalArgumentException> { card(InstrumentKind.BANK_ACCOUNT, productId = "p") }
        for (issuer in listOf(null, "northwind", "sender:NWBANK", "user:tidewater-bank")) card(issuerId = issuer)
    }

    // ------------------------------------------------------------ needsAnswer

    @Test
    fun needsAnswerTruthTable() {
        for (kind in InstrumentKind.entries) for (mapped in listOf(false, true)) for (unlisted in listOf(false, true)) for (archived in listOf(false, true)) {
            val isCard = kind != InstrumentKind.BANK_ACCOUNT
            // Combinations the init rules forbid do not exist, so they have no row.
            if (mapped && !isCard) continue
            if (unlisted && (mapped || !isCard)) continue
            val i = card(kind, productId = if (mapped) "northwind-gold" else null, archived = archived).copy(unlisted = unlisted)
            val expected = isCard && !mapped && !unlisted && !archived
            assertEquals(expected, i.needsAnswer, "$kind mapped=$mapped unlisted=$unlisted archived=$archived")
            assertEquals(isCard, i.isCard)
        }
        // The only rows that prompt: an unmapped, unanswered, visible card of either kind.
        assertTrue(card(InstrumentKind.CREDIT_CARD).needsAnswer)
        assertTrue(card(InstrumentKind.DEBIT_CARD).needsAnswer)
        assertTrue(card(issuerId = "sender:ZZTEST").needsAnswer)
        assertFalse(card(InstrumentKind.BANK_ACCOUNT).needsAnswer)
        assertFalse(card().copy(unlisted = true).needsAnswer)
        assertFalse(card(productId = "northwind-gold").needsAnswer)
        assertFalse(card(archived = true).needsAnswer)
    }

    // ------------------------------------------------------------ IssuerKeys

    @Test
    fun senderKeys() {
        assertEquals("sender:NWBANK", IssuerKeys.forSender("NWBANK"))
        assertEquals("NWBANK", IssuerKeys.senderOf("sender:NWBANK"))
        assertEquals("NW-BANK", IssuerKeys.senderOf(IssuerKeys.forSender("NW-BANK")))
        assertEquals("", IssuerKeys.senderOf("sender:"))
        assertNull(IssuerKeys.senderOf(null))
        assertNull(IssuerKeys.senderOf("northwind"))
        assertNull(IssuerKeys.senderOf("user:northwind"))
        assertNull(IssuerKeys.senderOf("user:sender:NWBANK"))
    }

    @Test
    fun typedBankSlugs() {
        val cases = mapOf(
            "Northwind" to "user:northwind",
            "northwind" to "user:northwind",
            "NORTHWIND BANK" to "user:northwind-bank",
            "  Northwind   Bank  " to "user:northwind-bank",
            "Tide & Water Co-op. Bank (Ltd)" to "user:tide-water-co-op-bank-ltd",
            "Meridian 24x7" to "user:meridian-24x7",
            "--Lakeshore--" to "user:lakeshore",
            "Lake_shore/Bank" to "user:lake-shore-bank",
            "sender:NWBANK" to "user:sender-nwbank",
            // Letters outside a-z are separators, not transliterated.
            "Mériðian Bank" to "user:m-ri-ian-bank",
            "" to "user:bank",
            "   " to "user:bank",
            "!!! ---" to "user:bank",
            "बैंक" to "user:bank",
        )
        for ((name, key) in cases) assertEquals(key, IssuerKeys.forTypedBank(name), "[$name]")
    }

    @Test
    fun typedBankSlugIsCutToFortyAndStable() {
        val long = "a".repeat(60)
        assertEquals("user:" + "a".repeat(40), IssuerKeys.forTypedBank(long))
        // A cut that lands on a separator does not leave a trailing "-".
        val onSeparator = "a".repeat(39) + " " + "b".repeat(10)
        assertEquals("user:" + "a".repeat(39), IssuerKeys.forTypedBank(onSeparator))
        val exact = "a".repeat(20) + " " + "b".repeat(19)
        assertEquals("user:" + "a".repeat(20) + "-" + "b".repeat(19), IssuerKeys.forTypedBank(exact))
        for (name in listOf(long, onSeparator, exact, "Northwind Bank", "")) {
            val key = IssuerKeys.forTypedBank(name)
            assertEquals(key, IssuerKeys.forTypedBank(name))
            assertTrue(key.removePrefix("user:").length in 1..40, key)
            assertTrue(Regex("user:[a-z0-9]+(-[a-z0-9]+)*").matches(key), key)
            assertTrue(IssuerKeys.isLocal(key))
        }
    }

    @Test
    fun localKeysAreToldApartFromCatalogIds() {
        assertTrue(IssuerKeys.isLocal("sender:NWBANK"))
        assertTrue(IssuerKeys.isLocal("user:northwind"))
        assertTrue(IssuerKeys.isLocal(IssuerKeys.forSender("ZZTEST")))
        assertTrue(IssuerKeys.isLocal(IssuerKeys.forTypedBank("")))
        assertFalse(IssuerKeys.isLocal(null))
        assertFalse(IssuerKeys.isLocal(""))
        assertFalse(IssuerKeys.isLocal("northwind"))
        assertFalse(IssuerKeys.isLocal("northwind-bank_2"))
    }

    // ------------------------------------------------------------ SenderFilter, transitional defaults

    /** A filter written before P34: it knows only normalise and accept. */
    @Suppress("OVERRIDE_DEPRECATION")
    private class OldFilter(private val senders: Map<String, Sender>) : SenderFilter {
        override fun normalise(header: String): String? = header.substringAfter('-').substringBefore('-').takeIf { it.any(Char::isLetter) }

        override fun accept(header: String): Sender? = normalise(header)?.let(senders::get)?.takeIf { it.kind != SenderKind.PROMOTIONAL }
    }

    @Test
    fun aFilterThatOnlyAcceptsClassifiesAsBefore() {
        val listed = Sender("NWBANK", "northwind", SenderKind.SERVICE)
        val filter = OldFilter(mapOf("NWBANK" to listed, "NWBOFR" to Sender("NWBOFR", "northwind", SenderKind.PROMOTIONAL)))
        assertEquals(SenderHeader("NWBANK", null), filter.parse("AD-NWBANK-S"))
        assertNull(filter.parse("+919000000001"))
        assertEquals(SenderVerdict.Known("NWBANK", SenderStanding.LISTED, "northwind"), filter.classify("AD-NWBANK-S"))
        val rejected = SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)
        assertEquals(rejected, filter.classify("AD-TDWTRB-S"))
        assertEquals(rejected, filter.classify("VM-NWBOFR-P"))
        assertEquals(rejected, filter.classify("+919000000001"))
    }

    /** A filter written to the spec: it knows only parse and classify. */
    private class NewFilter : SenderFilter {
        override fun parse(header: String): SenderHeader? =
            header.split('-').takeIf { it.size == 3 }?.let { SenderHeader(it[1], it[2].single()) }

        override fun classify(header: String): SenderVerdict {
            val h = parse(header) ?: return SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER)
            return when (h.key) {
                "NWBANK" -> SenderVerdict.Known(h.key, SenderStanding.LISTED, "northwind")
                "LKSHOR" -> SenderVerdict.Known(h.key, SenderStanding.LEARNED, IssuerKeys.forSender(h.key))
                else -> if (h.category == 'P') SenderVerdict.Rejected(IgnoreReason.PROMOTIONAL_SENDER) else SenderVerdict.Unknown(h.key, h.category)
            }
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun aFilterThatOnlyClassifiesStillAnswersTheOldCalls() {
        val filter = NewFilter()
        assertEquals("NWBANK", filter.normalise("AD-NWBANK-S"))
        assertNull(filter.normalise("9000000001"))
        assertEquals("northwind", filter.accept("AD-NWBANK-S")?.issuerId)
        assertEquals(Sender("LKSHOR", "sender:LKSHOR", SenderKind.TRANSACTIONAL), filter.accept("AD-LKSHOR-T"))
        assertNull(filter.accept("AD-ZZTEST-S"))
        assertNull(filter.accept("AD-ZZTEST-P"))
        assertNull(filter.accept("9000000001"))
    }
}
