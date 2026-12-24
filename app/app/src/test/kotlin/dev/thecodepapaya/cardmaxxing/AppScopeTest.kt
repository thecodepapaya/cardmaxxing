package dev.thecodepapaya.cardmaxxing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

class AppScopeTest {
    /** Without the backstop the exception reaches the thread's handler: Android kills the app, and runTest fails. */
    @Test
    fun `work that fails in the app's scope is contained and later work still runs`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + logUncaught)
        scope.launch { error("boom") }.join()
        var ran = false
        scope.launch { ran = true }.join()
        assertTrue(ran)
    }
}
