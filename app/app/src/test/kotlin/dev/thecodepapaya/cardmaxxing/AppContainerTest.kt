package dev.thecodepapaya.cardmaxxing

import android.app.Application
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class AppContainerTest {
    private var failures = 0
    private var opened = 0
    private val container = AppContainer(RuntimeEnvironment.getApplication()) {
        if (failures-- > 0) error("keystore busy")
        opened++
        TestDatabase.open(it)
    }

    @Test
    fun `sms works after a first open that failed, and is built once`() {
        failures = 1
        assertNull(container.sms)
        val sms = container.sms
        assertNotNull(sms)
        assertSame(sms, container.sms)
        assertEquals(1, opened)
    }

    @Test
    fun `net works after a first open that failed, and so does the template backend`() {
        failures = 2
        assertNull(container.net)
        val offline = container.templateBackend
        val net = container.net
        assertNotNull(net)
        assertSame(net, container.net)
        assertSame(net!!.templateBackend, container.templateBackend)
        assert(offline !== container.templateBackend)
    }

    @Test
    fun `a value that failed is tried again and a built one is kept`() {
        var calls = 0
        val kept = KeptOnSuccess("test", "it") { if (++calls < 3) error("not yet") else "built $calls" }
        assertNull(kept.getOrNull())
        assertNull(kept.getOrNull())
        assertEquals("built 3", kept.getOrNull())
        assertEquals("built 3", kept.getOrNull())
    }

    @Test
    fun `the sync coordinator is null while the database does not open, not an error`() {
        failures = 1
        assertNull(container.syncCoordinator())
        assertNotNull(container.syncCoordinator())
    }
}
