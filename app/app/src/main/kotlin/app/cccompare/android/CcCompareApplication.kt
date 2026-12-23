package app.cccompare.android

import android.app.Application
import android.content.Context
import app.cccompare.android.llm.GeminiNanoLlm
import app.cccompare.android.llm.OnDeviceLlmProvider
import app.cccompare.android.net.SyncCoordinator
import app.cccompare.android.net.SyncGraphProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class CcCompareApplication : Application(), SyncGraphProvider, OnDeviceLlmProvider {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Open the encrypted database and build the SMS graph off the main thread, before a receiver or worker needs it.
        container.appScope.launch(Dispatchers.IO) { container.sms }
    }

    /** For DailySyncWorker. Throws (the worker then fails) when this build has no usable API configuration. */
    override fun syncCoordinator(): SyncCoordinator =
        checkNotNull(container.net) { "network sync is not configured in this build" }.coordinator

    /** For ModelDownloadWorker. */
    override fun geminiNanoLlm(): GeminiNanoLlm = container.geminiNano
}

/** The process's dependency container, from any Context. */
val Context.appContainer: AppContainer
    get() = (applicationContext as CcCompareApplication).container
