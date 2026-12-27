package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.LearnedSenders
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone's sender directory: catalog, template senders and learned senders (phone-data-model.md 8.5). */
class SenderRegistryTest {
    /** Invented banks only. */
    private var pack = TestPacks.pack()
    private var templateVersion = 0L
    private var templateKeys = emptySet<String>()
    private var templateLoads = 0
    private val stored = object : LearnedSenders {
        val keys = LinkedHashSet<String>()
        var fail = false
        override suspend fun keys(): Set<String> = if (fail) error("database closed") else keys
        override suspend fun learn(key: String, seenAt: Instant): Boolean = if (fail) error("database closed") else keys.add(key)
    }
    private val catalogs = mutableListOf<List<Sender>>()
    private var failCatalogHook = false
    private val named = mutableListOf<Map<String, String>>()
    private val refused = LinkedHashSet<String>()
    private var grew = 0
    private val registry = SenderRegistry(
        pack = { pack },
        templateSetVersion = { templateVersion },
        loadTemplateKeys = {
            templateLoads++
            templateKeys
        },
        learnedStore = stored,
        loadRefused = { refused.toSet() },
        onListed = { of, banks ->
            if (failCatalogHook) error("database busy")
            catalogs += of.catalog.senders
            named += banks
        },
        onGrew = { grew++ },
    )

    /** The next pack becomes active: its catalog lists [senders], its bank-sender list has [banks]. */
    private fun activate(senders: List<Sender> = SENDERS, banks: Map<String, List<String>> = emptyMap()) {
        pack = TestPacks.pack(pack.version + 1, TestPacks.parts(TestPacks.catalogOf(senders), banks = banks))
    }

    private fun known(header: String) = registry.filter.classify(header) as? SenderVerdict.Known

    @Test
    fun `with no catalog a business sender is unknown, not rejected, and a phone number is rejected`() = runTest {
        registry.refresh()
        assertEquals(SenderVerdict.Unknown(SENDER_KEY, 'S'), registry.filter.classify(SENDER_HEADER))
        assertEquals(SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER), registry.filter.classify("+919000000001"))
        assertEquals(SenderVerdict.Rejected(IgnoreReason.PROMOTIONAL_SENDER), registry.filter.classify("VM-ZZTEST-P"))
        assertTrue(registry.knownKeys().isEmpty())
        assertEquals(0, grew)
    }

    @Test
    fun `a catalog lists its senders under their issuer, and the messages of a promotional one are tested`() = runTest {
        activate()
        registry.refresh()
        assertEquals(SenderVerdict.Known(SENDER_KEY, SenderStanding.LISTED, ISSUER), registry.filter.classify(SENDER_HEADER))
        assertEquals(SenderVerdict.Known("NWBOFR", SenderStanding.BANK_LIST, ISSUER), registry.filter.classify("VM-NWBOFR-S"))
        assertEquals(setOf(SENDER_KEY, "NWBOFR"), registry.knownKeys())
        assertTrue(registry.isListed(SENDER_KEY) && registry.isListed("NWBOFR"))
        assertTrue(!registry.isTested(SENDER_KEY) && registry.isTested("NWBOFR"))
        assertFalse(registry.isListed("TDWTRB"))
        assertEquals("cards found under a sender key can move to its bank", listOf(SENDERS), catalogs)
        assertEquals(1, grew)
    }

    @Test
    fun `a pack is taken once`() = runTest {
        activate()
        registry.refresh()
        registry.refresh()
        assertEquals(1, catalogs.size)
        activate()
        registry.refresh()
        assertEquals(2, catalogs.size)
        assertEquals("the same keys again: nothing to read again", 1, grew)
    }

    @Test
    fun `a catalog whose cards could not be moved counts as not loaded and is tried again`() = runTest {
        activate()
        failCatalogHook = true
        registry.refresh()
        assertEquals(null, known(SENDER_HEADER))
        failCatalogHook = false
        registry.refresh()
        assertEquals(ISSUER, known(SENDER_HEADER)?.issuerKey)
        assertEquals(1, catalogs.size)
    }

    @Test
    fun `template senders are known under a sender key, and follow the template set`() = runTest {
        templateKeys = setOf("TDWTRB")
        templateVersion = 5
        registry.refresh()
        assertEquals(SenderVerdict.Known("TDWTRB", SenderStanding.TEMPLATE, "sender:TDWTRB"), registry.filter.classify("VK-TDWTRB-T"))
        assertEquals(1, grew)
        registry.refresh()
        assertEquals("read once per template set version", 1, templateLoads)

        // A template the backend wrote for one message does not move the set version.
        templateKeys = setOf("TDWTRB", "MRDNBK")
        registry.refresh()
        assertEquals(null, known("AD-MRDNBK-S"))
        registry.templatesChanged()
        registry.refresh()
        assertEquals(SenderStanding.TEMPLATE, known("AD-MRDNBK-S")?.standing)
        assertEquals(2, grew)
    }

    @Test
    fun `the catalog wins over a template or learned sender of the same key`() = runTest {
        templateKeys = setOf(SENDER_KEY)
        stored.keys += SENDER_KEY
        registry.refresh()
        assertEquals("sender:$SENDER_KEY", known(SENDER_HEADER)?.issuerKey)
        activate(SENDERS.filter { it.key == SENDER_KEY })
        registry.refresh()
        assertEquals(SenderVerdict.Known(SENDER_KEY, SenderStanding.LISTED, ISSUER), registry.filter.classify(SENDER_HEADER))
        assertEquals("the key was known already", 1, grew)
    }

    @Test
    fun `a template that names a promotional sender does not lift the test of its messages`() = runTest {
        templateKeys = setOf("NWBOFR", "TDWTRB")
        activate()
        registry.refresh()
        assertEquals(SenderVerdict.Known("NWBOFR", SenderStanding.BANK_LIST, ISSUER), registry.filter.classify("VM-NWBOFR-S"))
        assertEquals(SenderStanding.TEMPLATE, known("AD-TDWTRB-S")?.standing)
        assertTrue(registry.isTested("NWBOFR") && !registry.isTested("TDWTRB"))
    }

    @Test
    fun `a learned sender is in the directory at once, and stored ones after a restart`() = runTest {
        registry.refresh()
        assertTrue(registry.learned.learn("LKSHOR", T0))
        assertEquals(SenderVerdict.Known("LKSHOR", SenderStanding.LEARNED, "sender:LKSHOR"), registry.filter.classify("JD-LKSHOR-S"))
        assertEquals(setOf("LKSHOR"), stored.keys)
        assertEquals(1, grew)
        assertFalse("counted again, not new", registry.learned.learn("LKSHOR", T0))
        assertEquals(1, grew)

        val restarted = SenderRegistry({ pack }, learnedStore = stored)
        restarted.refresh()
        assertEquals(setOf("LKSHOR"), restarted.knownKeys())
    }

    @Test
    fun `a sender whose card the user hid is refused until the card is shown again`() = runTest {
        registry.refresh()
        registry.learned.learn("LKSHOR", T0)
        assertTrue(registry.isLearned("LKSHOR"))

        refused += "LKSHOR"
        registry.refresh()
        assertTrue(registry.learned.isRefused("LKSHOR"))
        assertTrue(registry.filter.classify("JD-LKSHOR-S") is SenderVerdict.Unknown)
        assertFalse(registry.isLearned("LKSHOR"))
        // It writes again, twice even: the user's answer stands.
        registry.learned.learn("LKSHOR", T0)
        assertTrue(registry.filter.classify("JD-LKSHOR-S") is SenderVerdict.Unknown)

        refused.clear()
        registry.refresh()
        assertFalse(registry.learned.isRefused("LKSHOR"))
        assertEquals(SenderStanding.LEARNED, known("JD-LKSHOR-S")?.standing)
    }

    @Test
    fun `learned means the phone alone knows it`() = runTest {
        stored.keys += listOf(SENDER_KEY, "TDWTRB", "LKSHOR")
        templateKeys = setOf("TDWTRB")
        activate()
        registry.refresh()
        assertEquals(listOf(false, false, true, false), listOf(SENDER_KEY, "TDWTRB", "LKSHOR", "MRDNBK").map(registry::isLearned))
    }

    @Test
    fun `a sender that could not be stored is not in the directory`() = runTest {
        registry.refresh()
        stored.fail = true
        assertTrue(runCatching { registry.learned.learn("LKSHOR", T0) }.isFailure)
        assertTrue(registry.filter.classify("JD-LKSHOR-S") is SenderVerdict.Unknown)
    }

    @Test
    fun `learned senders that could not be read at first are read later, and one learned meanwhile is kept`() = runTest {
        stored.keys += "MRDNBK"
        stored.fail = true
        registry.refresh()
        assertTrue(registry.knownKeys().isEmpty())
        stored.fail = false
        registry.learned.learn("LKSHOR", T0)
        registry.refresh()
        assertEquals(setOf("MRDNBK", "LKSHOR"), registry.knownKeys())
    }

    @Test
    fun `a government notice from an unknown sender is rejected`() = runTest {
        registry.refresh()
        assertEquals(SenderVerdict.Rejected(IgnoreReason.UNREGISTERED_SENDER), registry.filter.classify("AX-ZZTEST-G"))
    }

    private fun banks(vararg senders: Pair<String, String>) = senders.groupBy({ it.second }, { it.first })

    @Test
    fun `with no catalog the banks of the list the app ships are known`() = runTest {
        activate(emptyList(), banks("TDWTRB" to "tidewater"))
        registry.refresh()
        assertEquals(SenderVerdict.Known("TDWTRB", SenderStanding.BANK_LIST, "tidewater"), registry.filter.classify("AD-TDWTRB-S"))
        assertTrue(registry.isListed("TDWTRB"))
        assertFalse(registry.isLearned("TDWTRB"))
        assertEquals(setOf("TDWTRB"), registry.knownKeys())
        assertEquals(listOf(mapOf("TDWTRB" to "tidewater")), named)
        registry.refresh()
        assertEquals("nothing changed", 1, named.size)
        assertEquals(1, grew)

        // A newer pack while the app runs.
        activate(emptyList(), banks("TDWTRB" to "tidewater", "MRDNBK" to "meridian"))
        registry.refresh()
        assertEquals("meridian", known("AD-MRDNBK-S")?.issuerKey)
        assertEquals(2, grew)
    }

    @Test
    fun `the catalog decides about its own banks, whatever the list the app ships says`() = runTest {
        activate(banks = mapOf("wrong-bank" to listOf(SENDER_KEY, "NWBOFR"), ISSUER to listOf("NWOLD"), "tidewater" to listOf("TDWTRB")))
        registry.refresh()
        assertEquals(SenderVerdict.Known(SENDER_KEY, SenderStanding.LISTED, ISSUER), registry.filter.classify(SENDER_HEADER))
        assertEquals(SenderVerdict.Known("NWBOFR", SenderStanding.BANK_LIST, ISSUER), registry.filter.classify("VM-NWBOFR-S"))
        assertTrue("a header the catalog no longer gives the bank", registry.filter.classify("AD-NWOLD-S") is SenderVerdict.Unknown)
        assertEquals("tidewater", known("AD-TDWTRB-S")?.issuerKey)
    }

    @Test
    fun `a learned sender keeps its standing and gets its bank, and one the user refused stays refused`() = runTest {
        activate(emptyList(), banks("LKSHOR" to "lakeshore", "TDWTRB" to "tidewater"))
        stored.keys += "LKSHOR"
        refused += listOf("LKSHOR", "TDWTRB")
        registry.refresh()
        assertTrue(registry.filter.classify("JD-LKSHOR-S") is SenderVerdict.Unknown)
        assertTrue(registry.learned.isRefused("LKSHOR"))
        assertEquals("never learned: a hidden card refuses a bank no more than a listed one", SenderStanding.BANK_LIST, known("AD-TDWTRB-S")?.standing)
        assertEquals(setOf("TDWTRB"), named.last().keys)

        refused.clear()
        registry.refresh()
        assertEquals(SenderVerdict.Known("LKSHOR", SenderStanding.LEARNED, "lakeshore"), registry.filter.classify("JD-LKSHOR-S"))
        assertEquals(setOf("LKSHOR", "TDWTRB"), named.last().keys)
    }
}
