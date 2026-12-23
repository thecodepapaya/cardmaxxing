package app.cccompare.android

import android.content.Context
import app.cccompare.android.data.AppDatabase
import app.cccompare.android.data.DataModule
import app.cccompare.android.data.DatabaseFactory
import java.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Manual dependency container (no annotation-processing DI). One instance per process, owned by
 * [CcCompareApplication]. Everything is created lazily so the encrypted database is opened only when first used,
 * off the main thread by whichever caller touches it first.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    /** Application-lifetime scope for work that must outlive a screen. */
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val clock: Clock = Clock.systemUTC()

    val database: AppDatabase by lazy { DatabaseFactory.open(appContext) }

    val data: DataModule by lazy { DataModule(database) }

    /** SMS ingestion graph (sms package). Assigned by the app wiring once its parsing ports exist; see SmsModule. */
    @Volatile
    var sms: app.cccompare.android.sms.SmsModule? = null
}
