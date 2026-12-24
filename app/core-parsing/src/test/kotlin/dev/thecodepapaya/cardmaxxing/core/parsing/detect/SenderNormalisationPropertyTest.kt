package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Sender filtering and template-format.md 5.1 as properties. The sender filter (SenderKeys) and the template engine
 * (Normalization) share one normaliser and must never disagree, or a message could be stored by one and matched
 * under another id. Sender ids are invented.
 */
class SenderNormalisationPropertyTest {

    private val alnum = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"

    private fun key(r: Random, min: Int = 3) = (1..r.nextInt(min, 21)).joinToString("") { alnum[r.nextInt(alnum.length)].toString() }

    private fun randomCase(s: String, r: Random) = s.map { if (r.nextBoolean()) it.lowercaseChar() else it }.joinToString("")

    @Test
    fun `operator prefix, category suffix, case and outer blanks never change the key`() {
        val r = Random(518)
        repeat(5000) {
            val k = key(r)
            val prefix = if (r.nextInt(4) == 0) "" else "${alnum[r.nextInt(alnum.length)]}${alnum[r.nextInt(alnum.length)]}-"
            val suffix = if (r.nextInt(3) == 0) "" else "-" + alnum[r.nextInt(26)] // any single letter (5.1 step 3)
            val blanks = listOf("", " ", "\t", " \t ")
            val header = blanks.random(r) + randomCase(prefix + k + suffix, r) + blanks.random(r)
            // A two-character key with no prefix looks like a prefix itself ("AB-S" -> "S"); every longer one survives.
            assertEquals(k, SenderKeys.normalise(header), header)
            assertEquals(SenderKeys.normalise(header), Normalization.senderId(header), header)
            val category = suffix.lastOrNull()
            assertEquals(category, SenderKeys.parse(header)?.category, header)
        }
    }

    @Test
    fun `inner hyphens never change the key`() {
        val r = Random(522)
        repeat(3000) {
            val k = key(r, min = 4)
            // Hyphens between characters, never leaving a single trailing letter (that would be a category) and
            // never after exactly two leading characters (that would be an operator prefix).
            val cuts = (3 until k.length - 1).filter { r.nextInt(4) == 0 }
            val hyphenated = buildString { k.forEachIndexed { i, c -> if (i in cuts) append('-'); append(c) } }
            for (header in listOf("VM-$hyphenated", "VM-$hyphenated-S", randomCase("jd-$hyphenated-x", r))) {
                assertEquals(k, SenderKeys.normalise(header), header)
                assertEquals(k, Normalization.senderId(header), header)
            }
        }
    }

    @Test
    fun `both normalisers agree on arbitrary input`() {
        val r = Random(519)
        val alphabet = "AaBbHhDdFfCcKk09-+ \t.\u00A0\u0130\u0131ÄŞ_"
        repeat(20000) {
            val s = (0 until r.nextInt(0, 26)).joinToString("") { alphabet[r.nextInt(alphabet.length)].toString() }
            assertEquals(SenderKeys.normalise(s), Normalization.senderId(s), "'$s'")
            SenderKeys.normalise(s)?.let { assertEquals(it, SenderKeys.normalise(it), "normalising twice changed '$s'") }
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "+919000000001", "+91-9000000001", "", " ", "-", "--", "-S", "A", "AD-A-S", "HDFC BK", "HDFC_BK", "HDFC.BK",
            "ABCDEFGHIJKLMNOPQRSTU", // 21 characters
            "VM-ABCDEFGHIJ-KLMNOPQRSTU-S", // 21 once the inner hyphen goes
            "HDFCB\u041A", // Cyrillic capital Ka, looks like K
            "ＨＤＦＣＢＫ", // full-width letters
            "hdfcbk\u0131", // dotless i does not upper-case to ASCII
            "\u00A0HDFCBK", // only space and tab are trimmed
        ],
    )
    fun `invalid sender headers normalise to nothing`(header: String) {
        assertNull(SenderKeys.normalise(header))
        assertNull(Normalization.senderId(header))
    }

    @Test
    fun `headers the closed suffix list used to refuse`() {
        assertEquals("AD", SenderKeys.normalise("AD-")) // no prefix to drop, the hyphen goes (step 4)
        assertEquals("HDFCBKX", SenderKeys.normalise("AD-HDFCBK-X-S")) // one suffix letter is dropped, the inner hyphen goes
        assertEquals("HDFC", SenderKeys.normalise("AD-HD-FC-S"))
        assertEquals("NWBANK", SenderKeys.normalise("AD-NWBANK-X"))
        assertEquals('X', SenderKeys.parse("ad-nwbank-x")?.category)
        assertNull(SenderKeys.parse("VM-NWBANK")?.category)
        assertEquals("NWBANK", SenderKeys.normalise("JM-NW-BANK"))
    }

    @Test
    fun `a key of digits only is not a business key`() {
        assertEquals("9000000001", SenderKeys.normalise("9000000001"))
        for (k in listOf("9000000001", "56161", "00")) assertEquals(false, SenderKeys.isBusinessKey(k), k)
        for (k in listOf("NWBANK", "N1", "5616A1")) assertEquals(true, SenderKeys.isBusinessKey(k), k)
    }

    @Test
    fun `boundary lengths`() {
        assertEquals("AB", SenderKeys.normalise("VM-AB"))
        assertEquals("AB", SenderKeys.normalise("VM-AB-S"))
        assertNull(SenderKeys.normalise("AB-S")) // "AB-" is read as the operator prefix, leaving "S"
        assertEquals("A".repeat(20), SenderKeys.normalise("JD-" + "a".repeat(20) + "-t"))
        assertNull(SenderKeys.normalise("JD-" + "A".repeat(21) + "-T"))
    }

    // ------------------------------------------------------------------------------------------------ the filter

    private val txn = Sender("TSTBNK", "sample-issuer", SenderKind.TRANSACTIONAL)
    private val svc = Sender("TSTSVC", "sample-issuer", SenderKind.SERVICE)
    private val promo = Sender("TSTOFR", "sample-issuer", SenderKind.PROMOTIONAL)
    private val filter = RegistrySenderFilter(listOf(txn, svc, promo))

    @Test
    fun `every header shape of a registered key reaches the same sender, promotional keys never do`() {
        val r = Random(520)
        for (s in listOf(txn, svc, promo)) {
            repeat(300) {
                val header = randomCase("${alnum[r.nextInt(26)]}${alnum[r.nextInt(26)]}-${s.key}-${alnum[r.nextInt(26)]}", r)
                if (s.kind == SenderKind.PROMOTIONAL) assertNull(filter.accept(header), header) else assertSame(s, filter.accept(header), header)
            }
        }
    }

    @Test
    fun `keys that are not registered are refused, however close they look`() {
        val near = listOf("TSTBN", "TSTBNKK", "TSTBNK1", "TST8NK", "TSTBNK\u200B", "AD-TSTBNK-SS", "AD-TSTBNK-X-S", "AD-TSTBNK-9")
        for (h in near) assertNull(filter.accept(h), h)
        // The same key written another way is the same sender (5.1 steps 3 and 4).
        for (h in listOf("T-STBNK", "AD-TSTBNK-X", "AD-TST-BNK")) assertSame(txn, filter.accept(h), h)
        val r = Random(521)
        repeat(3000) {
            val k = key(r)
            if (k != txn.key && k != svc.key && k != promo.key) assertNull(filter.accept("AD-$k-T"), k)
        }
    }

    @Test
    fun `an empty registry accepts nothing`() {
        val empty = RegistrySenderFilter(emptyList())
        for (h in listOf("AD-TSTBNK-S", "TSTBNK", "")) assertNull(empty.accept(h))
    }
}
