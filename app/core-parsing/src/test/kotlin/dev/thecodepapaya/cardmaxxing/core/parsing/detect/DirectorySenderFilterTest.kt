package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.ports.IgnoreReason
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader
import dev.thecodepapaya.cardmaxxing.core.ports.SenderStanding
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Known
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Rejected
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict.Unknown
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The header table of phone-data-model.md 8.5, row by row. Banks and keys are invented. */
class DirectorySenderFilterTest {
    private val unregistered = Rejected(IgnoreReason.UNREGISTERED_SENDER)
    private val promotional = Rejected(IgnoreReason.PROMOTIONAL_SENDER)

    private val filter = DirectorySenderFilter(
        listed = mapOf("NWBANK" to "northwind-bank", "TDWTRB" to "tidewater-bank"),
        bankIssuers = mapOf("NWOFFR" to "northwind-bank"),
        templateKeys = setOf("MRDNBK", "NWBANK"),
        learnedKeys = setOf("LKSHOR", "MRDNBK"),
    )

    @Test
    fun `row 1 - a header that does not normalise, or has no letter, is unregistered`() {
        for (h in listOf("", " ", "+919000000001", "+91 90000 00001", "9000000001", "09000000001", "56161", "VM-56161", "59-0990", "A", "NW BANK")) {
            assertEquals(unregistered, filter.classify(h), "'$h'")
        }
    }

    @Test
    fun `personal numbers and short codes are refused even when someone lists or learns them`() {
        val odd = DirectorySenderFilter(
            listed = mapOf("9000000001" to "northwind-bank"), templateKeys = setOf("56161"), learnedKeys = setOf("567678"),
        )
        for (h in listOf("9000000001", "56161", "567678", "VM-567678-S")) assertEquals(unregistered, odd.classify(h), h)
    }

    @Test
    fun `row 2 - suffix P is promotional, whatever lists the key`() {
        for (h in listOf("AD-NWBANK-P", "ad-nwbank-p", "NWBANK-P", "VM-MRDNBK-P", "JD-LKSHOR-P", "AD-NWOFFR-P", "AX-ZZTEST-P")) {
            assertEquals(promotional, filter.classify(h), h)
        }
    }

    @Test
    fun `row 3 - a catalog key is listed under its catalog issuer`() {
        for (h in listOf("NWBANK", "AD-NWBANK-S", "AD-NWBANK-T", "AD-NWBANK-G", "AD-NWBANK-X", "ad-nwbank", "JM-NW-BANK", " \tVM-NWBANK-S ")) {
            assertEquals(Known("NWBANK", SenderStanding.LISTED, "northwind-bank"), filter.classify(h), h)
        }
        assertEquals(Known("TDWTRB", SenderStanding.LISTED, "tidewater-bank"), filter.classify("VK-TDWTRB-S"))
    }

    @Test
    fun `row 4 - else a template sender is known under a sender issuer`() {
        for (h in listOf("MRDNBK", "AD-MRDNBK-S", "AD-MRDNBK-G", "jk-mrdnbk-q")) {
            assertEquals(Known("MRDNBK", SenderStanding.TEMPLATE, "sender:MRDNBK"), filter.classify(h), h)
        }
    }

    @Test
    fun `row 5 - else a learned sender is known under a sender issuer`() {
        for (h in listOf("LKSHOR", "AD-LKSHOR-S", "AD-LKSHOR-G", "AD-LKSHOR")) {
            assertEquals(Known("LKSHOR", SenderStanding.LEARNED, "sender:LKSHOR"), filter.classify(h), h)
        }
    }

    @Test
    fun `row 7 - else suffix G is unregistered`() {
        for (h in listOf("AD-ZZTEST-G", "ZZTEST-G", "ad-zztest-g")) assertEquals(unregistered, filter.classify(h), h)
    }

    @Test
    fun `row 9 - else the sender is unknown, with its suffix letter`() {
        assertEquals(Unknown("ZZTEST", 'S'), filter.classify("AD-ZZTEST-S"))
        assertEquals(Unknown("ZZTEST", 'T'), filter.classify("ad-zztest-t"))
        assertEquals(Unknown("ZZTEST", 'X'), filter.classify("AD-ZZTEST-X"))
        assertEquals(Unknown("ZZTEST", null), filter.classify("VM-ZZTEST"))
        assertEquals(Unknown("ZZTEST", null), filter.classify("VM-ZZ-TEST"))
        assertEquals(Unknown("ZZ1234", null), filter.classify("ZZ1234"))
    }

    /** The header list: ACMEST and LKSHOR are registered to shops, NWCARD to a bank. */
    private val classes = HeaderClasses { key ->
        when (key) {
            "ACMEST", "LKSHOR", "MRDNBK", "NWBANK", "NWOFFR" -> HeaderClass.OTHER
            "NWCARD" -> HeaderClass.FINANCIAL
            else -> null
        }
    }

    @Test
    fun `row 8 - a header the operators' list gives to a business that is no bank is unregistered, whatever its suffix`() {
        val f = DirectorySenderFilter(headerClasses = classes)
        for (h in listOf("ACMEST", "AD-ACMEST", "AD-ACMEST-S", "ad-acmest-t", "VM-ACMEST-X", "JD-ACME-ST", "AD-ACMEST-G")) {
            assertEquals(unregistered, f.classify(h), h)
        }
        assertEquals(promotional, f.classify("AD-ACMEST-P"))
    }

    @Test
    fun `row 8 - the list decides nothing for a key the catalog, a template or this phone already knows`() {
        val f = DirectorySenderFilter(
            listed = mapOf("NWBANK" to "northwind-bank"), bankIssuers = mapOf("NWOFFR" to "northwind-bank"),
            templateKeys = setOf("MRDNBK"), learnedKeys = setOf("LKSHOR"), headerClasses = classes,
        )
        assertEquals(Known("NWBANK", SenderStanding.LISTED, "northwind-bank"), f.classify("AD-NWBANK-S"))
        assertEquals(Known("MRDNBK", SenderStanding.TEMPLATE, "sender:MRDNBK"), f.classify("AD-MRDNBK-S"))
        assertEquals(Known("LKSHOR", SenderStanding.LEARNED, "sender:LKSHOR"), f.classify("AD-LKSHOR-S"))
        assertEquals(Known("NWOFFR", SenderStanding.BANK_LIST, "northwind-bank"), f.classify("AD-NWOFFR-S"))
        assertEquals(setOf("NWBANK", "MRDNBK", "LKSHOR", "NWOFFR"), f.knownKeys)
    }

    @Test
    fun `row 9 - a financial header and one the list does not have are unknown exactly as without a list`() {
        val with = DirectorySenderFilter(headerClasses = classes)
        val without = DirectorySenderFilter()
        for (h in listOf("AD-NWCARD-S", "NWCARD", "VM-NWCARD-T", "AD-ZZTEST-S", "ZZTEST", "AD-ZZTEST-G", "AD-ZZTEST-P", "56161", "+919000000001")) {
            assertEquals(without.classify(h), with.classify(h), h)
        }
        assertEquals(Unknown("NWCARD", 'S'), with.classify("AD-NWCARD-S"))
    }

    @Test
    fun `the list is not asked about a header that is rejected or known anyway`() {
        val asked = mutableListOf<String>()
        val f = DirectorySenderFilter(
            listed = mapOf("NWBANK" to "northwind-bank"), learnedKeys = setOf("LKSHOR"),
            headerClasses = { asked += it; null },
        )
        for (h in listOf("AD-NWBANK-S", "AD-LKSHOR-S", "AD-ZZTEST-P", "AD-ZZTEST-G", "+919000000001", "56161")) f.classify(h)
        assertEquals(emptyList<String>(), asked)
        f.classify("AD-ZZTEST-S")
        assertEquals(listOf("ZZTEST"), asked)
    }

    @Test
    fun `with no catalog every sender is template, learned or unknown`() {
        val bare = DirectorySenderFilter(templateKeys = setOf("MRDNBK"), learnedKeys = setOf("LKSHOR"))
        assertEquals(Known("MRDNBK", SenderStanding.TEMPLATE, "sender:MRDNBK"), bare.classify("AD-MRDNBK-S"))
        assertEquals(Known("LKSHOR", SenderStanding.LEARNED, "sender:LKSHOR"), bare.classify("AD-LKSHOR-S"))
        assertEquals(Unknown("NWBANK", 'S'), bare.classify("AD-NWBANK-S"))
        assertEquals(Unknown("NWBANK", 'S'), DirectorySenderFilter().classify("AD-NWBANK-S"))
        assertEquals(promotional, DirectorySenderFilter().classify("AD-NWBANK-P"))
        assertEquals(unregistered, DirectorySenderFilter().classify("+919000000001"))
    }

    @Test
    fun `parse keeps the suffix letter, normalise gives the key`() {
        assertEquals(SenderHeader("NWBANK", 'S'), filter.parse("AD-NWBANK-S"))
        assertEquals(SenderHeader("NWBANK", 'P'), filter.parse("ad-nwbank-p"))
        assertEquals(SenderHeader("NWBANK", null), filter.parse("JM-NW-BANK"))
        assertEquals("NWBANK", filter.normalise("AD-NWBANK-Q"))
        assertNull(filter.parse("+919000000001"))
        assertNull(filter.normalise(""))
    }

    @Test
    fun `known keys are listed, template, learned and bank keys`() {
        assertEquals(setOf("NWBANK", "TDWTRB", "MRDNBK", "LKSHOR", "NWOFFR"), filter.knownKeys)
        assertEquals(emptySet<String>(), DirectorySenderFilter().knownKeys)
    }

    @Test
    fun `the directory is a copy of what it was built from`() {
        val listed = mutableMapOf("NWBANK" to "northwind-bank")
        val learned = mutableSetOf<String>()
        val f = DirectorySenderFilter(listed = listed, learnedKeys = learned)
        listed.clear()
        learned += "ZZTEST"
        assertEquals(Known("NWBANK", SenderStanding.LISTED, "northwind-bank"), f.classify("NWBANK"))
        assertEquals(Unknown("ZZTEST", null), f.classify("ZZTEST"))
    }

    @Test
    fun `built from the catalog registry, a promotional entry is its bank's sender whose messages are tested`() {
        val senders = listOf(
            Sender("NWBANK", "northwind-bank", SenderKind.TRANSACTIONAL),
            Sender("NWSRVC", "northwind-bank", SenderKind.SERVICE),
            Sender("NWOFFR", "northwind-bank", SenderKind.PROMOTIONAL),
        )
        val f = DirectorySenderFilter.of(senders, learnedKeys = setOf("LKSHOR"), bankIssuers = BankSenderList.EMPTY.under(senders))
        assertEquals(Known("NWBANK", SenderStanding.LISTED, "northwind-bank"), f.classify("AD-NWBANK-S"))
        assertEquals(Known("NWSRVC", SenderStanding.LISTED, "northwind-bank"), f.classify("AD-NWSRVC"))
        assertEquals(Known("NWOFFR", SenderStanding.BANK_LIST, "northwind-bank"), f.classify("AD-NWOFFR-S"))
        assertEquals(promotional, f.classify("AD-NWOFFR-P"))
        assertEquals(Known("LKSHOR", SenderStanding.LEARNED, "sender:LKSHOR"), f.classify("LKSHOR"))
    }

    @Suppress("DEPRECATION")
    @Test
    fun `the transitional accept answers for known senders only`() {
        assertEquals(Sender("NWBANK", "northwind-bank", SenderKind.TRANSACTIONAL), filter.accept("AD-NWBANK-S"))
        assertEquals("sender:LKSHOR", filter.accept("AD-LKSHOR-S")?.issuerId)
        assertNull(filter.accept("AD-NWBANK-P"))
        assertNull(filter.accept("AD-ZZTEST-S"))
        assertNull(filter.accept("+919000000001"))
    }

    // ------------------------------------------------------------------------------------------------ properties

    private val letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val alnum = letters + "0123456789"

    private fun randomCase(s: String, r: Random) = s.map { if (r.nextBoolean()) it.lowercaseChar() else it }.joinToString("")

    /** A header of [key] that is neither promotional nor a government notice: any prefix, case, blanks, other suffix. */
    private fun variant(key: String, r: Random): String {
        val prefix = if (r.nextInt(3) == 0) "" else "${alnum[r.nextInt(alnum.length)]}${alnum[r.nextInt(alnum.length)]}-"
        val other = letters.filter { it != 'P' && it != 'G' }
        val suffix = if (r.nextInt(3) == 0) "" else "-${other[r.nextInt(other.length)]}"
        val blanks = listOf("", " ", "\t")
        return blanks.random(r) + randomCase(prefix + key + suffix, r) + blanks.random(r)
    }

    private fun SenderVerdict.withoutCategory(): SenderVerdict = if (this is Unknown) copy(category = null) else this

    @Test
    fun `changing only the header variant of one key never changes the verdict`() {
        val r = Random(20261225)
        val keys = listOf("NWBANK", "TDWTRB", "MRDNBK", "LKSHOR", "NWOFFR", "ZZTEST", "ZZ9", "QQQQQQQQQQQQQQQQQQQQ")
        for (key in keys) {
            val expected = filter.classify(key).withoutCategory()
            repeat(500) {
                val header = variant(key, r)
                assertEquals(expected, filter.classify(header).withoutCategory(), "'$header'")
            }
        }
    }

    @Test
    fun `a P header is rejected as promotional for every key with a letter`() {
        val r = Random(20261226)
        repeat(3000) {
            val key = (1..r.nextInt(3, 12)).joinToString("") { alnum[r.nextInt(alnum.length)].toString() }
            val verdict = filter.classify(randomCase("AD-$key-P", r))
            assertEquals(if (key.any { it in letters }) promotional else unregistered, verdict, key)
        }
    }

    @Test
    fun `no string of digits, blanks, plus signs and hyphens is ever known or unknown`() {
        val r = Random(20261227)
        val alphabet = "0123456789 +-"
        repeat(20000) {
            val h = (0 until r.nextInt(0, 16)).joinToString("") { alphabet[r.nextInt(alphabet.length)].toString() }
            assertEquals(unregistered, filter.classify(h), "'$h'")
        }
    }

    @Test
    fun `classify never throws and always agrees with parse`() {
        val r = Random(20261228)
        val alphabet = "AaNnWwBbKkPpGgSs09-+ \t.\u00A0\u0130\u0131_₹"
        repeat(20000) {
            val h = (0 until r.nextInt(0, 26)).joinToString("") { alphabet[r.nextInt(alphabet.length)].toString() }
            val parsed = filter.parse(h)
            when (val v = filter.classify(h)) {
                is Known -> assertEquals(parsed?.key, v.key, "'$h'")
                is Unknown -> assertEquals(parsed, SenderHeader(v.key, v.category), "'$h'")
                is Rejected -> Unit
            }
            if (parsed == null) assertEquals(unregistered, filter.classify(h), "'$h'")
        }
    }

    @Test
    fun `the bank-sender list comes last of the known, and names the bank of a template or learned key`() {
        val keys = listOf("NWBANK", "NWOFFR", "MRDNBK", "LKSHOR", "TDWTRB", "ACMEST")
        val f = DirectorySenderFilter(
            listed = mapOf("NWBANK" to "northwind-bank"), templateKeys = setOf("MRDNBK"), learnedKeys = setOf("LKSHOR"),
            headerClasses = { if (it == "TDWTRB" || it == "ACMEST") HeaderClass.OTHER else null },
            bankIssuers = keys.dropLast(1).associateWith { "bank-of-${it.lowercase()}" },
        )
        assertEquals(Known("NWBANK", SenderStanding.LISTED, "northwind-bank"), f.classify("AD-NWBANK-S"))
        assertEquals(Known("NWOFFR", SenderStanding.BANK_LIST, "bank-of-nwoffr"), f.classify("AD-NWOFFR-S"))
        assertEquals(Known("MRDNBK", SenderStanding.TEMPLATE, "bank-of-mrdnbk"), f.classify("AD-MRDNBK-S"))
        assertEquals(Known("LKSHOR", SenderStanding.LEARNED, "bank-of-lkshor"), f.classify("AD-LKSHOR-S"))
        for (h in listOf("TDWTRB", "AD-TDWTRB-S", "AD-TDWTRB-T", "AD-TDWTRB-G")) assertEquals(Known("TDWTRB", SenderStanding.BANK_LIST, "bank-of-tdwtrb"), f.classify(h), h)
        assertEquals(promotional, f.classify("AD-TDWTRB-P"), "a promotional message of a bank is one")
        assertEquals(unregistered, f.classify("AD-ACMEST-S"))
        assertEquals(setOf("NWBANK", "NWOFFR", "MRDNBK", "LKSHOR", "TDWTRB"), f.knownKeys)
        assertEquals(unregistered, DirectorySenderFilter(bankIssuers = mapOf("9000000001" to "x")).classify("9000000001"))
    }

    @Test
    fun `a header of the wallet list is known whatever its shop is, but a bank's stays the bank's`() {
        val f = DirectorySenderFilter(
            listed = mapOf("NWBANK" to "northwind-bank"), templateKeys = setOf("MRDNBK"), learnedKeys = setOf("LKSHOR"),
            headerClasses = { if (it == "ACMEST") HeaderClass.OTHER else null }, bankIssuers = mapOf("TDWTRB" to "tidewater"),
            walletKeys = setOf("ACMEST", "NWBANK", "MRDNBK", "LKSHOR", "TDWTRB"),
        )
        val standing = f.knownKeys.associateWith { (f.classify("AD-$it-S") as Known).standing }
        val expected = mapOf(
            "NWBANK" to SenderStanding.LISTED, "MRDNBK" to SenderStanding.TEMPLATE, "TDWTRB" to SenderStanding.BANK_LIST,
            "LKSHOR" to SenderStanding.WALLET, "ACMEST" to SenderStanding.WALLET,
        )
        assertEquals(expected, standing)
        assertEquals(promotional, f.classify("AD-ACMEST-P"))
    }
}
