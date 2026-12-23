package dev.thecodepapaya.cardmaxxing.sms

import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import java.time.Instant

/**
 * One PDU of an incoming SMS, as Android delivers it. A long SMS arrives as several parts in one broadcast.
 *
 * [timestampMillis] is the service-centre timestamp ([android.telephony.SmsMessage.getTimestampMillis]). The inbox
 * stores the same value in its `date_sent` column, so a message seen live and later read by the inbox backfill gets
 * the same `receivedAt` and therefore the same RawSmsId (no duplicate).
 */
data class SmsPart(val address: String?, val body: String?, val timestampMillis: Long)

/** Joins the parts of a broadcast into whole messages. Pure. */
object SmsAssembler {

    /**
     * Consecutive parts from the same address form one message, bodies joined in order (as the inbox stores them).
     * The message time is the first part's timestamp. Parts without an address or with an empty joined body are dropped.
     */
    fun assemble(parts: List<SmsPart>): List<IncomingSms> {
        val result = mutableListOf<IncomingSms>()
        var address: String? = null
        var time = 0L
        val body = StringBuilder()

        fun flush() {
            val a = address
            if (a != null && a.isNotBlank() && body.isNotEmpty()) {
                result += IncomingSms(senderHeader = a, body = body.toString(), receivedAt = Instant.ofEpochMilli(time))
            }
            body.setLength(0)
        }

        for (part in parts) {
            if (part.address != address || address == null) {
                flush()
                address = part.address
                time = part.timestampMillis
            }
            part.body?.let { body.append(it) }
        }
        flush()
        return result
    }
}
