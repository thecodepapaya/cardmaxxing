package dev.thecodepapaya.cardmaxxing.data

import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.data.repository.AccountAnswerRepository
import dev.thecodepapaya.cardmaxxing.data.repository.DerivedCacheRepository
import dev.thecodepapaya.cardmaxxing.data.repository.EventRepository
import dev.thecodepapaya.cardmaxxing.data.repository.InstrumentMerger
import dev.thecodepapaya.cardmaxxing.data.repository.InstrumentRepository
import dev.thecodepapaya.cardmaxxing.data.repository.LearnedSenderRepository
import dev.thecodepapaya.cardmaxxing.data.repository.PackRepository
import dev.thecodepapaya.cardmaxxing.data.repository.RawSmsRepository
import dev.thecodepapaya.cardmaxxing.data.repository.ReviewQueueRepository
import dev.thecodepapaya.cardmaxxing.data.repository.SyncStateRepository
import dev.thecodepapaya.cardmaxxing.data.repository.TemplateRepository
import dev.thecodepapaya.cardmaxxing.pack.CurrentPack

/** Every repository over one opened [AppDatabase]. Built once by the app's dependency container. */
class DataModule(val database: AppDatabase, wording: () -> Wording = { CurrentPack.shared.pack.wording }) {
    val instruments = InstrumentRepository(database)
    val instrumentMerger = InstrumentMerger(database, wording)
    val learnedSenders = LearnedSenderRepository(database)
    val rawSms = RawSmsRepository(database)
    val events = EventRepository(database)
    val templates = TemplateRepository(database)
    val reviewQueue = ReviewQueueRepository(database)
    val accountAnswers = AccountAnswerRepository(database)
    val derivedCaches = DerivedCacheRepository(database)
    val packs = PackRepository(database)
    val syncState = SyncStateRepository(database)
}
