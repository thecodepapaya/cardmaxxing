package app.cccompare.android.data

import app.cccompare.android.data.repository.CatalogRepository
import app.cccompare.android.data.repository.DerivedCacheRepository
import app.cccompare.android.data.repository.EventRepository
import app.cccompare.android.data.repository.InstrumentRepository
import app.cccompare.android.data.repository.RawSmsRepository
import app.cccompare.android.data.repository.ReviewQueueRepository
import app.cccompare.android.data.repository.SyncStateRepository
import app.cccompare.android.data.repository.TemplateRepository

/** Every repository over one opened [AppDatabase]. Built once by the app's dependency container. */
class DataModule(val database: AppDatabase) {
    val instruments = InstrumentRepository(database)
    val rawSms = RawSmsRepository(database)
    val events = EventRepository(database)
    val templates = TemplateRepository(database)
    val reviewQueue = ReviewQueueRepository(database)
    val derivedCaches = DerivedCacheRepository(database)
    val catalog = CatalogRepository(database)
    val syncState = SyncStateRepository(database)
}
