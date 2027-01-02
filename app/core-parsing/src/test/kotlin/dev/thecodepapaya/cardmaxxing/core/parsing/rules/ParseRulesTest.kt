package dev.thecodepapaya.cardmaxxing.core.parsing.rules

import dev.thecodepapaya.cardmaxxing.core.model.EventType
import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.ports.LlmExtraction
import java.io.File
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The part `parse_rules` (data-pack.md section 17): what an edit of the data alone does, and what it cannot do. */
class ParseRulesTest {
    private val shipped: Map<String, List<String>> =
        Json.parseToJsonElement(BundledPack.read("parse_rules.json").decodeToString()).jsonObject.getValue("lists").jsonObject
            .mapValues { (_, words) -> words.jsonArray.map { it.jsonPrimitive.content } }

    private fun wording(edit: (MutableMap<String, List<String>>) -> Unit = {}): Wording {
        val lists = JsonObject(shipped.toMutableMap().also(edit).mapValues { (_, words) -> JsonArray(words.map(::JsonPrimitive)) })
        return Wording(ParseRules.parse(JsonObject(mapOf("format" to JsonPrimitive(1), "lists" to lists)).toString().toByteArray()))
    }

    private fun MutableMap<String, List<String>>.add(list: WordList, vararg words: String) = put(list.id, getValue(list.id) + words)
    private fun MutableMap<String, List<String>>.drop(list: WordList, vararg words: String) = put(list.id, (getValue(list.id) - words.toSet()).ifEmpty { listOf("filler" + list.ordinal) })

    private fun Wording.read(text: String): LlmExtraction? =
        detector.detect("NWBANK", text).takeIf { it.likelyEvent }?.let { structural.extract(text, AT, it.type) }

    @Test
    fun `a verb the pack adds is read with no change of the code`() {
        val text = "Rs 500.00 zapped on Card XX4321 at ACME STORE on 24-12-26."
        assertNull(wording().read(text))
        assertFalse(wording().admissionGate.admits(text))

        val taught = wording { it.add(WordList.MONEY_OUT, "zapped") }
        val read = taught.read(text)!!
        assertEquals(EventType.SPEND, read.eventType)
        assertEquals(mapOf("amount" to "50000", "card_last4" to "4321", "merchant" to "ACME STORE", "txn_date" to "2026-12-24"), read.fields.associate { it.name to it.value })
        assertTrue(taught.admissionGate.admits(text))

        assertNull(taught.read("Rs 500.00 will be zapped on Card XX4321 at ACME STORE on 24-12-26."), "a new verb can be to come like any other")
        assertNull(taught.read("Rs 500.00 zapped on Card XX4321 at ACME STORE was declined."))
        assertNull(taught.read("Rs 500.00 zapped at ACME STORE."), "no ending: an engine rule, in no list")
    }

    @Test
    fun `a verb the pack adds is read beside an amount with no currency mark, and opens no unknown sender`() {
        val texts = listOf(
            "A/c XX1234 zapped by 500 on 24-12-26.",
            "You zapped 500 on Card XX4321 at ACME STORE.",
            "500 zapped from A/c XX1234 on 24-12-26.",
        )
        val marked = wording { it.add(WordList.MONEY_OUT, "zapped") }
        val taught = wording { lists -> listOf(WordList.MONEY_OUT, WordList.UNMARKED_MOVED, WordList.UNMARKED_TOLD, WordList.UNMARKED_OUT).forEach { lists.add(it, "zapped") } }
        for (text in texts) {
            assertNull(wording().read(text), text)
            assertNull(marked.read(text), text)
            assertEquals("50000", taught.read(text)?.fields?.single { it.name == "amount" }?.value, text)
            assertTrue(taught.admissionGate.admitsFromLearned(text), text)
            assertFalse(taught.admissionGate.admits(text), text)
        }
        assertNull(taught.read("Reward points: you zapped 500 on Card XX4321."))
    }

    @Test
    fun `a pack that drops a word for a payment that was not made is as safe as before`() {
        val lists = WordList.entries.filter { it.core.isNotEmpty() }
        val bare = wording { words -> lists.forEach { words.drop(it, *it.core.toTypedArray()) } }
        val unread = listOf(
            "Rs 500.00 spent on Card XX4321 at ACME STORE was declined.",
            "Txn of Rs 500.00 on Card XX4321 at ACME STORE failed.",
            "Rs 500.00 will be debited from A/c XX1234 on 24-12-26.",
            "Rs 500.00 debited from A/c XX1234 is scheduled for 24-12-26.",
            "123456 is the OTP for Rs 500.00 spent on Card XX4321 at ACME STORE.",
            "Get Rs 500.00 credited to your Card XX4321 instantly. Apply now.",
            "Pre-approved loan of Rs 50000 credited to A/c XX1234 in minutes.",
            "Reward points: you received 500 on Card XX4321.",
            "Your request: 500 debited from A/c XX1234 on 24-12-26 was declined.",
        )
        for (text in unread) {
            assertNull(wording().read(text), text)
            assertNull(bare.read(text), text)
            assertFalse(bare.admissionGate.admits(text), text)
        }
        assertEquals(EventType.REFUND, bare.read("Rs 500.00 refunded to Card XX4321 by ACME STORE.")?.eventType)
    }

    /** Each edit passes the reader, and is a slip somebody could make. */
    @Test
    fun `no edit turns a payment round, hides that it was not made or opens an unknown sender`() {
        fun safe(text: String, type: EventType? = null, edit: (MutableMap<String, List<String>>) -> Unit) {
            val (before, after) = wording() to wording(edit)
            assertEquals(type, before.read(text)?.eventType, text)
            assertEquals(type, after.read(text)?.eventType, text)
            assertEquals(before.admissionGate.admits(text), after.admissionGate.admits(text), text)
        }
        safe("Rs 500.00 debited on Card XX4321 at ACME STORE.", EventType.SPEND) { it.drop(WordList.MONEY_OUT, "debited"); it.add(WordList.MONEY_IN, "debited") }
        safe("Your A/c XX1234 is debited for Rs 500.00 and ACME STORE credited.") { it.drop(WordList.MONEY_OUT, "debited") }
        safe("Rs 500.00 credited to A/c XX1234 on 24-12-26.", EventType.PAYMENT_RECEIVED) { it.add(WordList.MONEY_BACK, "credited to") }
        safe("Your payment of Rs 500.00 has been credited to your Credit Card XX4321.", EventType.PAYMENT_RECEIVED) { it.add(WordList.BACK_NOUNS, "payment") }
        safe("Your NEFT transaction for Rs 500.00 has been credited to A/c XX1234.") { it.drop(WordList.OWN_TRANSFER_NOUNS, "neft", "transaction") }
        safe("Your A/c XX1234 is debited, Bal Rs 5000.00") { it.drop(WordList.BALANCE_WORDS, "bal") }
        safe("Rs 500.00 spent on Card XX4321 at ACME STORE was canceled.") { it.drop(WordList.FAILED, "canceled") }
        safe("Rs 500.00 spent on Card XX4321 at Acme Store Declined") { it.add(WordList.NAMING_WORDS, "declined") }
        safe("Rs 500.00 spent on Card XX4321 at Acme Store Unable to process") { it.add(WordList.NAMING_WORDS, "unable") }
        safe("Rs 500.00 will be zapped from A/c XX1234.") { it.add(WordList.MONEY_OUT, "will be zapped") }
        safe("Rs 500.00 is due from Card XX4321.") { it.add(WordList.MONEY_OUT, "is due") }
        safe("Card XX4321 blocked for Rs 500.00") { it.add(WordList.CARD_USED, "blocked") }
        safe("OTP Rs 500.00 on Card XX4321 at ACME STORE.") { it.add(WordList.TXN_NOUNS, "otp") }
        safe("Limit Rs 90000 on your Card XX4321.") { it.add(WordList.TXN_NOUNS, "limit") }
        safe("Need Rs 50000 credited to your A/c XX1234 by NEFT? Call us.") { it.drop(WordList.OFFER_INVITES, "need") }
        safe("Rs 500.00 credited to your trading a/c XX1234.") { it.drop(WordList.HOLDING_WORDS, "trading") }
        safe("Rs 500.00 paid by card for order XX4321.") { it.drop(WordList.NUMBERED_THINGS, "order") }
        safe("Rs 500.00 debited from A/c XX1234 on 24-12-26. Transfer of Rs 20.00.", null) { it.add(WordList.BALANCE_WORDS, "of") }
        safe("TEST USER has requested Rs 500.00. Request received for A/c XX1234.") { it.add(WordList.TRANSFER_RAILS, "request") }
    }

    @Test
    fun `no condition the pack adds hides a credit that came, and none it drops books one that did not`() {
        val came = listOf(
            "Rs 500.00 credited to A/c XX1234 on 24-12-26." to EventType.PAYMENT_RECEIVED,
            "Rs 500.00 refunded to your Card XX4321 by ACME STORE." to EventType.REFUND,
            "Dear Customer, payment of Rs 500.00 received on your Credit Card XX4321." to EventType.PAYMENT_RECEIVED,
        )
        val hostile = listOf("credited", "refunded", "received", "refund", "payment", "amount", "rs", "inr", "dear", "to your", "your card", "credited to", "of rs", "on")
        for (word in hostile) for ((text, type) in came) {
            assertEquals(type, wording { lists -> if (word !in lists.getValue("conditions")) lists.add(WordList.CONDITIONS, word) }.read(text)?.eventType, "$word: $text")
        }
        val promised = "Rs 500.00 credited back to Card XX4321 if the order is cancelled."
        assertNull(wording { it.drop(WordList.CONDITIONS, *WordList.CONDITIONS.core.toTypedArray()) }.read(promised))
        val worded = "As soon as the order is cancelled, Rs 500.00 is credited back to Card XX4321."
        assertEquals(EventType.REFUND, wording().read(worded)?.eventType)
        assertNull(wording { it.add(WordList.CONDITIONS, "as soon as") }.read(worded))
    }

    @Test
    fun `the words the app always has are in the file it ships, and none of that file is left out`() {
        val rules = wording().rules
        for (list in WordList.entries) {
            assertEquals(emptyList<String>(), list.core - shipped.getValue(list.id).toSet(), list.id)
            assertEquals(emptyList<String>(), shipped.getValue(list.id) - rules[list], "${list.id}: says the opposite of its list by a word the app knows")
        }
    }

    /** One more word in one of these could open the reader, so no pack has them. */
    @Test
    fun `the marks of rupees, card and account words, cues and footers are in no pack`() {
        val fixed = listOf(
            "rupee_marks", "card_words", "account_words", "payment_means", "footers", "bill_nouns", "source_cues", "destination_cues", "benefit_cues",
            "place_cues", "wallet_into_cues", "abbreviations",
        )
        for (id in fixed) assertThrows(IllegalArgumentException::class.java, { wording { it[id] = listOf("was") } }, id)
    }

    @Test
    fun `the order of the words changes nothing`() {
        val turned = wording { lists -> lists.replaceAll { _, words -> words.reversed() } }
        for (list in WordList.entries) assertEquals(wording().rules.any(list), turned.rules.any(list), list.id)
    }

    @Test
    fun `a word is literal, and an apostrophe is either of the two`() {
        val rules = wording { it.add(WordList.FAILED, "won't go", "e-pay/x") }.rules
        val failed = Regex("""\b${rules.any(WordList.FAILED)}\b""")
        assertTrue(failed.containsMatchIn("it won\u2019t go") && failed.containsMatchIn("it won't go") && failed.containsMatchIn("an e-pay/x"))
        assertFalse(failed.containsMatchIn("e pay x"))
    }

    @Test
    fun `words for a kind of account label it and change nothing that is read`() {
        val kinds = listOf(WordList.PPF_ACCOUNTS, WordList.SSY_ACCOUNTS, WordList.RD_ACCOUNTS, WordList.FD_ACCOUNTS)
        // As bad as a pack can make them: the words of payments themselves.
        val hostile = wording { lists -> kinds.forEach { lists.add(it, "debited", "credited", "salary", "savings", "otp") } }
        for (text in listOf(
            "Rs 500.00 debited from A/c XX1234 at ACME STORE on 24-12-26.",
            "Your Savings A/c XX1234 is credited with Rs 500.00 on 24-12-26.",
            "Your PPF A/c XX1234 is credited with Rs 500.00 on 24-12-26.",
            "Rs 500.00 spent on Credit Card XX4321 at ACME STORE on 24-12-26.",
        )) assertEquals(wording {}.read(text), hostile.read(text), text)
        assertEquals(emptyList<Any>(), hostile.accountKinds.of("Your Savings A/c XX1234 is credited with Rs 500.00."))
    }

    /** The whole of what is refused is in docs/specs/fixtures/pack/mutations.json, for the scraper too. */
    @Test
    fun `a file that breaks a rule is refused`() {
        fun refused(edit: (MutableMap<String, List<String>>) -> Unit) = assertThrows(IllegalArgumentException::class.java) { wording(edit) }
        refused { it.remove("failed") }
        refused { it["more"] = listOf("word") }
        refused { it["failed"] = emptyList() }
        refused { it.add(WordList.MONEY_OUT, "your card") }
        refused { it.add(WordList.MONEY_OUT, "credited") }
        refused { it.add(WordList.MONEY_IN, "failed") }
        refused { it.add(WordList.MONEY_OUT, "spent.*") }
        refused { it.add(WordList.PAYEE_CUES, "out of") }
        refused { it.add(WordList.EMI_SIGNS, "emi") }
    }

    @Test
    fun `the schema has the same lists, each of the same kind`() {
        val spec = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/specs/data-pack/manifest.schema.json") }.first { it.exists() }
        val lists = Json.parseToJsonElement(spec.readText()).jsonObject.getValue("\$defs").jsonObject.getValue("parse_rules").jsonObject
            .getValue("properties").jsonObject.getValue("lists").jsonObject
        val kinds = lists.getValue("properties").jsonObject.mapValues { (_, ref) -> ref.jsonObject.getValue("\$ref").jsonPrimitive.content.substringAfter("parse_") }
        assertEquals(WordList.entries.associate { it.id to it.kind.name.lowercase() }, kinds)
        assertEquals(kinds.keys, lists.getValue("required").jsonArray.map { it.jsonPrimitive.content }.toSet())
    }

    private companion object {
        val AT: Instant = Instant.parse("2026-12-24T10:00:00Z")
    }
}
