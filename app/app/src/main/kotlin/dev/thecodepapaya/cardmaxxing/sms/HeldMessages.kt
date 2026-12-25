package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.RawSms
import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import dev.thecodepapaya.cardmaxxing.core.ports.SenderFilter
import dev.thecodepapaya.cardmaxxing.core.ports.SenderVerdict
import java.time.Clock
import java.time.Duration

/**
 * The first messages of senders the phone does not know (yet): stored PENDING, nothing read from them, waiting for a
 * second message to confirm the sender (phone-data-model.md 8.5, "Confirming a new sender"). One that waited [KEPT_FOR]
 * is deleted: the phone does not keep a message of a sender it never came to know. When the sender is confirmed later,
 * the inbox is read again and brings it back, if it is still there.
 */
class HeldMessages(
    private val queries: BacklogQueries,
    private val senderFilter: SenderFilter,
    private val inFlight: InFlightIds,
    private val delete: suspend (RawSmsId) -> Boolean,
    private val clock: Clock,
) {
    /** True for a stored message whose sender is in no directory: only another message of that sender can change that. */
    fun isHeld(sms: RawSms): Boolean =
        sms.status == ParseStatus.PENDING && senderFilter.classify(sms.senderHeader) !is SenderVerdict.Known

    /** Deletes the held messages received more than [KEPT_FOR] ago. Returns how many. */
    suspend fun expire(): Int {
        val before = clock.instant().minus(KEPT_FOR)
        var deleted = 0
        for (sms in queries.rawWithStatus(ParseStatus.PENDING)) {
            if (!sms.receivedAt.isBefore(before) || !isHeld(sms) || !inFlight.tryAcquire(sms.id)) continue
            try {
                if (delete(sms.id)) deleted++
            } finally {
                inFlight.release(sms.id)
            }
        }
        return deleted
    }

    companion object {
        /** Longer than a month, so that a bank with one payment a month is confirmed by its second. */
        val KEPT_FOR: Duration = Duration.ofDays(45)
    }
}
