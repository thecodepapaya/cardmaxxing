package dev.thecodepapaya.cardmaxxing.net

import android.app.Application
import androidx.work.ListenableWorker.Result
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class DailySyncWorkerTest {
    private fun provider(coordinator: () -> SyncCoordinator?) = object : SyncGraphProvider {
        override fun syncCoordinator() = coordinator()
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
            val broken = object : TemplateStore by FakeTemplateStore() {
                override suspend fun datasetVersion(): Long = error("disk full")
            }
            val coordinator = SyncCoordinator(
                TemplateSyncer(HttpTemplateBackend(server.client()), broken),
                CatalogSync(server.client(), SignedSnapshotVerifier(Fixtures.testKeys), FakeCatalogStore()),
                FakeSyncState(),
                onTemplatesChanged = {},
            )
            assertEquals(Result.retry(), DailySyncWorker.run(provider { coordinator }, 0))
        }
    }
}
