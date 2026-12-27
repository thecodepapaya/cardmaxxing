package dev.thecodepapaya.cardmaxxing.core.model.pack

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** The pack's `wallets` part, data-pack.md section 16. What a reader refuses is in fixtures/pack/mutations.json. */
class WalletDirectoryTest {
    private fun provider(id: String, headers: String, phrases: String) =
        """{"id":"$id","name":"$id","headers":[$headers],"phrases":[$phrases]}"""

    private fun directory(vararg providers: String) =
        WalletDirectory.parse("""{"format":1,"providers":[${providers.joinToString(",")}]}""".toByteArray())

    private val two = directory(
        provider("lantern-cash", """"LNTRNC","SHPPAY"""", """"lantern cash","lcash balance""""),
        provider("orchard-money", """"SHPPAY"""", """"orchard money""""),
    )

    @Test
    fun `a header gives every wallet it sends for`() {
        assertEquals(listOf("lantern-cash"), two.providersFor("LNTRNC").map { it.id })
        assertEquals(listOf("lantern-cash", "orchard-money"), two.providersFor("SHPPAY").map { it.id })
        assertEquals(emptyList<WalletDirectory.Provider>(), two.providersFor("OTHERS"))
    }

    @Test
    fun `the words of the text decide between the wallets of one header`() {
        fun match(text: String, header: String = "SHPPAY") = two.match(header, text)?.id
        assertEquals("lantern-cash", match("Rs 120 paid from Lantern Cash."))
        assertEquals("orchard-money", match("Rs 40 added to your ORCHARD MONEY"))
        assertEquals("lantern-cash", match("LCash\n balance: Rs 300", "LNTRNC"))
        assertEquals("lantern-cash", match("Lantern-Cash"))
        assertNull(match("Orchard Money: Rs 40 added", "LNTRNC"), "another header's wallet")
        assertNull(match("Orchard Money: Rs 40 added", "OTHERS"), "an unknown header")
        assertNull(match("Rs 40 off your next order"), "no wallet named")
        assertNull(match("Rs 40 moved from Lantern Cash to Orchard Money"), "two wallets named")
    }

    @Test
    fun `a phrase matches whole words only`() {
        for (text in listOf("Golantern cash", "lantern cashback", "lantern cashé", "lantern big cash", "")) assertNull(two.match("LNTRNC", text), text)
        val short = directory(provider("apple", """"SHPPAY"""", """"apay balance""""))
        assertNull(short.match("SHPPAY", "Repay balance of Rs 40"))
        assertEquals("apple", short.match("SHPPAY", "Rs 40 paid using APay Balance.")?.id)
    }

    @Test
    fun `an empty list knows no wallet`() {
        assertNull(directory().match("SHPPAY", "Lantern Cash"))
    }

    @Test
    fun `a list that breaks a rule is refused`() {
        fun refused(vararg providers: String) = assertThrows(IllegalArgumentException::class.java) { directory(*providers) }
        refused(provider("a", "", """"lantern cash""""))
        refused(provider("a", """"LNTRNC"""", ""))
        refused(provider("a", """"LNTRNC"""", """"wallet balance""""))
        refused(provider("a", """"LNTRNC"""", """"lantern cash""""), provider("b", """"OTHERS"""", """"lantern cash""""))
        refused(*(100..300).map { provider("p$it", """"LNTRNC"""", """"wallet$it"""") }.toTypedArray())
    }

    @Test
    fun `the bundled list reads`() {
        WalletDirectory.parse(BundledPack.read("wallets.json"))
    }
}
