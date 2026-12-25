package dev.thecodepapaya.cardmaxxing.data.repository

import androidx.room3.withWriteTransaction
import dev.thecodepapaya.cardmaxxing.core.ports.LearnedSenders
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.data.LearnedSenderDao
import dev.thecodepapaya.cardmaxxing.data.LearnedSenderEntity
import java.time.Instant

/**
 * Senders the admission gate let in (phone-data-model.md 8.5), in the table learned_senders: the key, when it was
 * first and last seen, and a count. No message text. Phone state: never rebuilt, never synced, never sent.
 */
class LearnedSenderRepository(private val db: AppDatabase) : LearnedSenders {
    private val dao = db.learnedSenderDao()

    /** Every one ever learned. The sender directory leaves out those the user refused by hiding their cards (8.5). */
    override suspend fun keys(): Set<String> = dao.keys().toSet()

    override suspend fun learn(key: String, seenAt: Instant): Boolean = db.withWriteTransaction {
        val at = seenAt.toEpochMilli()
        val added = dao.insertIfAbsent(LearnedSenderEntity(key, firstSeenAt = at, lastSeenAt = at, messageCount = 1)) != -1L
        if (!added) dao.countMessage(key, at)
        added
    }
}
