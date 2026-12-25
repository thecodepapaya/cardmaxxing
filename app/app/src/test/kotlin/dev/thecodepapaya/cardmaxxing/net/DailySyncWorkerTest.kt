package dev.thecodepapaya.cardmaxxing.net

import android.app.Application
import androidx.room3.executeSQL
import androidx.room3.withWriteTransaction
import androidx.work.ListenableWorker.Result
import dev.thecodepapaya.cardmaxxing.data.DataModule
import dev.thecodepapaya.cardmaxxing.data.TestDatabase
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack
import dev.thecodepapaya.cardmaxxing.pack.PackStore
import dev.thecodepapaya.cardmaxxing.pack.TestPacks
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DailySyncWorkerTest {
    private fun provider(sync: () -> PackSync?) = object : SyncGraphProvider {
        override fun packSync() = sync()
    }

    @Test
    fun `a database that does not open is tried again, up to the limit`() = runTest {
        val closed = provider { null }
        for (attempt in 0 until DailySyncWorker.MAX_ATTEMPTS) assertEquals(Result.retry(), DailySyncWorker.run(closed, attempt))
        assertEquals(Result.failure(), DailySyncWorker.run(closed, DailySyncWorker.MAX_ATTEMPTS))
    }

    @Test
    fun `a build without a usable configuration fails at once`() = runTest {
        assertEquals(Result.failure(), DailySyncWorker.run(provider { error("bad config") }, 0))
    }

    @Test
    fun `a database that fails during the sync is tried again`() = runTest {
        MockApiServer().use { server ->
            val db = TestDatabase.open(RuntimeEnvironment.getApplication())
            val data = DataModule(db)
            val current = CurrentPack(TestPacks.pack())
            val sync = PackSync(server.client(), Fixtures.testKeys, current, PackStore(data, current, Fixtures.testKeys), data.syncState, {})
            assertEquals(Result.success(), DailySyncWorker.run(provider { sync }, 0))
            server.on("GET", "/v1/pack/manifest") { MockApiServer.Reply(200, TestPacks.signed(2, TestPacks.parts())) }
            db.withWriteTransaction { executeSQL("CREATE TRIGGER full BEFORE INSERT ON packs BEGIN SELECT RAISE(ABORT, 'disk full'); END") }
            assertEquals(Result.retry(), DailySyncWorker.run(provider { sync }, 0))
            db.close()
        }
    }
}
