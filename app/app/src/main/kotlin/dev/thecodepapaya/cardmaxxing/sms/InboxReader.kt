package dev.thecodepapaya.cardmaxxing.sms

import android.content.ContentResolver
import android.os.Bundle
import android.provider.Telephony
import dev.thecodepapaya.cardmaxxing.core.ports.IncomingSms
import java.time.Instant

/**
 * One inbox row. [rowId] is the provider's `_id`, used as the backfill cursor. [hasSentTime] is false when the row has no
 * `date_sent`: its time is then when it arrived, not the one [SmsReceiver] saw, so its RawSmsId is another one too.
 */
data class InboxMessage(val rowId: Long, val sms: IncomingSms, val hasSentTime: Boolean = true)

/** Reads historical SMS in ascending `_id` order, a batch at a time. */
fun interface InboxReader {
    /** Up to [limit] messages with `_id` greater than [afterRowId], ascending. Empty when there are no more; throws when the inbox cannot be read. */
    fun readBatch(afterRowId: Long, limit: Int): List<InboxMessage>

    /** How many messages have an `_id` greater than [afterRowId], without reading them; null when that is not known. */
    fun count(afterRowId: Long): Int? = null

    /**
     * The smallest `_id` up to [upToRowId] of a message whose sender header [matches], or null when there is none. Only
     * ids and headers are read, never a text. A reader that cannot tell says 1: start from the beginning.
     */
    fun firstRowFrom(upToRowId: Long, matches: (header: String) -> Boolean): Long? = 1L
}

/**
 * [InboxReader] over the SMS content provider (`content://sms/inbox`). Needs READ_SMS.
 *
 * The message time is `date_sent` (the service-centre timestamp, the same value [SmsReceiver] sees), falling back to
 * `date` when a row has no `date_sent`. The first keeps RawSmsId identical for a message seen live and again here; a row
 * without it is compared by its text ([InboxMessage.hasSentTime], [InboxBackfill]).
 */
class ContentResolverInboxReader(private val resolver: ContentResolver) : InboxReader {

    override fun readBatch(afterRowId: Long, limit: Int): List<InboxMessage> {
        require(limit > 0)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${Telephony.Sms._ID} > ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(afterRowId.toString()))
            putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${Telephony.Sms._ID} ASC")
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
        }
        val out = ArrayList<InboxMessage>(limit)
        val cursor = checkNotNull(resolver.query(Telephony.Sms.Inbox.CONTENT_URI, PROJECTION, args, null)) { "the SMS provider gave no cursor" }
        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(Telephony.Sms._ID)
            val addrCol = c.getColumnIndexOrThrow(Telephony.Sms.ADDRESS)
            val bodyCol = c.getColumnIndexOrThrow(Telephony.Sms.BODY)
            val dateCol = c.getColumnIndexOrThrow(Telephony.Sms.DATE)
            val sentCol = c.getColumnIndexOrThrow(Telephony.Sms.DATE_SENT)
            // Some providers ignore QUERY_ARG_LIMIT; stop at the limit regardless.
            while (out.size < limit && c.moveToNext()) {
                val rowId = c.getLong(idCol)
                val address = if (c.isNull(addrCol)) null else c.getString(addrCol)
                val body = if (c.isNull(bodyCol)) null else c.getString(bodyCol)
                val sent = if (c.isNull(sentCol)) null else c.getLong(sentCol)
                val date = if (c.isNull(dateCol)) null else c.getLong(dateCol)
                out += inboxRow(rowId, address, body, sent, date)
            }
        }
        return out
    }

    /** Ids only: no message is read. */
    override fun count(afterRowId: Long): Int? =
        resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI, arrayOf(Telephony.Sms._ID), "${Telephony.Sms._ID} > ?", arrayOf(afterRowId.toString()), null,
        )?.use { it.count }

    /** Ids and headers only: no message is read. */
    override fun firstRowFrom(upToRowId: Long, matches: (header: String) -> Boolean): Long? {
        val cursor = resolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(Telephony.Sms._ID, Telephony.Sms.ADDRESS),
            "${Telephony.Sms._ID} <= ?",
            arrayOf(upToRowId.toString()),
            "${Telephony.Sms._ID} ASC",
        ) ?: return 1L
        cursor.use { c ->
            while (c.moveToNext()) if (!c.isNull(1) && matches(c.getString(1))) return c.getLong(0)
        }
        return null
    }

    companion object {
        /**
         * One provider row as an [InboxMessage]. The time is `date_sent` when positive, else `date`. A row with no
         * address or body still yields a message (blank header, rejected by the sender filter) so the cursor moves
         * past it.
         */
        internal fun inboxRow(rowId: Long, address: String?, body: String?, dateSent: Long?, date: Long?): InboxMessage {
            val sent = dateSent ?: 0L
            val millis = if (sent > 0) sent else (date ?: 0L)
            val at = Instant.ofEpochMilli(millis)
            return if (address.isNullOrBlank() || body.isNullOrEmpty()) {
                InboxMessage(rowId, IncomingSms("", "", at))
            } else {
                InboxMessage(rowId, IncomingSms(address, body, at), hasSentTime = sent > 0)
            }
        }

        private val PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
        )
    }
}
