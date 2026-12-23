package app.cccompare.android.sms

import android.content.ContentResolver
import android.os.Bundle
import android.provider.Telephony
import app.cccompare.core.ports.IncomingSms
import java.time.Instant

/** One inbox row. [rowId] is the provider's `_id`, used as the backfill cursor. */
data class InboxMessage(val rowId: Long, val sms: IncomingSms)

/** Reads historical SMS in ascending `_id` order, a batch at a time. */
fun interface InboxReader {
    /** Up to [limit] messages with `_id` greater than [afterRowId], ascending. Empty when there are no more. */
    fun readBatch(afterRowId: Long, limit: Int): List<InboxMessage>
}

/**
 * [InboxReader] over the SMS content provider (`content://sms/inbox`). Needs READ_SMS.
 *
 * The message time is `date_sent` (the service-centre timestamp, the same value [SmsReceiver] sees), falling back to
 * `date` when a row has no `date_sent`. That keeps RawSmsId identical for a message seen live and again here.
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
        resolver.query(Telephony.Sms.Inbox.CONTENT_URI, PROJECTION, args, null)?.use { c ->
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
                val sent = if (c.isNull(sentCol)) 0L else c.getLong(sentCol)
                val date = if (c.isNull(dateCol)) 0L else c.getLong(dateCol)
                val millis = if (sent > 0) sent else date
                if (address.isNullOrBlank() || body.isNullOrEmpty()) {
                    // Keep the cursor moving past unusable rows by emitting nothing for them but remembering the id.
                    out += InboxMessage(rowId, IncomingSms("", "", Instant.ofEpochMilli(millis)))
                } else {
                    out += InboxMessage(rowId, IncomingSms(address, body, Instant.ofEpochMilli(millis)))
                }
            }
        }
        return out
    }

    companion object {
        private val PROJECTION = arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
        )
    }
}
