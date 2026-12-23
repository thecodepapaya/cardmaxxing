package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.SenderLookup
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SenderRegistryTest {
    private var version: Long? = null
    private var loads = 0
    private var fail = false
    private val registry = SenderRegistry(
        installedVersion = { version },
        loadSenders = {
            loads++
            if (fail) error("snapshot failed verification")
            SENDERS
        },
    )

    @Test
    fun `nothing is accepted before a catalog is installed`() = runTest {
        registry.refresh()
        assertNull(registry.filter.accept(SENDER_HEADER))
        assertEquals(0, loads)
        assertFalse(registry.isLoaded)
        assertNull(registry.acceptedSenderKeys())
    }

    @Test
    fun `accepted keys leave out promotional senders`() = runTest {
        version = 1
        registry.refresh()
        assertTrue(registry.isLoaded)
        assertEquals(setOf(SENDER_KEY), registry.acceptedSenderKeys())
    }

    @Test
    fun `a failed first load leaves the registry unloaded`() = runTest {
        version = 1
        fail = true
        registry.refresh()
        assertFalse(registry.isLoaded)
        assertNull(registry.acceptedSenderKeys())
    }

    @Test
    fun `the registry loads once per catalog version`() = runTest {
        version = 3
        registry.refresh()
        registry.refresh()
        assertEquals(ISSUER, registry.filter.accept(SENDER_HEADER)?.issuerId)
        assertEquals(1, loads)
        version = 4
        registry.refresh()
        assertEquals(2, loads)
    }

    @Test
    fun `promotional and unknown senders are rejected, promotional is still looked up`() = runTest {
        version = 1
        registry.refresh()
        assertNull(registry.filter.accept("VM-NWBOFR-P"))
        assertNull(registry.filter.accept("+919000000001"))
        assertNull(registry.filter.accept("AD-UNKNWN-S"))
        assertEquals(SenderKind.PROMOTIONAL, (registry.filter as SenderLookup).lookup("NWBOFR")?.kind)
    }

    @Test
    fun `a failed load keeps the previous filter and retries next time`() = runTest {
        version = 1
        registry.refresh()
        version = 2
        fail = true
        registry.refresh()
        assertEquals(ISSUER, registry.filter.accept(SENDER_HEADER)?.issuerId)
        fail = false
        registry.refresh()
        assertEquals(3, loads)
    }
}
