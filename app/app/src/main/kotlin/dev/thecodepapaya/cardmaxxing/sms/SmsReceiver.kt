package dev.thecodepapaya.cardmaxxing.sms

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import dev.thecodepapaya.cardmaxxing.appContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Receives every incoming SMS (RECEIVE_SMS). Parts are joined into whole messages and handed to the pipeline at once
 * in ON_ARRIVAL mode. The sender directory is asked before anything is stored: a message from a personal number or a
 * promotional sender is dropped from its header alone, and one from a business sender in no directory unless it passes
 * the admission gate; neither is written anywhere (D18, P34). The message text is never logged.
 *
 * Work runs under [goAsync] with a time budget. Whatever does not finish in time is picked up by the inbox catch-up
 * of the next batch run (the RawSmsId is the same, so nothing is stored twice).
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val parts = try {
            Telephony.Sms.Intents.getMessagesFromIntent(intent).orEmpty().filterNotNull().map {
                SmsPart(address = it.originatingAddress ?: it.displayOriginatingAddress, body = it.messageBody, timestampMillis = it.timestampMillis)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "unreadable SMS broadcast")
            return
        }
        val messages = SmsAssembler.assemble(parts)
        if (messages.isEmpty()) return

        val container = context.appContainer
        val pending = goAsync()
        container.appScope.launch(Dispatchers.IO) {
            try {
                // Off the main thread: the first use opens the encrypted database.
                val done = withTimeoutOrNull(ARRIVAL_BUDGET_MS) { container.sms?.onArrival(messages) }
                // No SMS graph (the database did not open), timed out, or see needsBatch: the batch retries what was stored and catches up from the inbox.
                if (done == null || done.needsBatch) SmsWork.enqueueBatch(context.applicationContext)
            } catch (e: Exception) {
                Log.w(TAG, "SMS ingestion failed: ${e.javaClass.simpleName}")
                SmsWork.enqueueBatch(context.applicationContext)
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "SmsReceiver"

        /** Below the 10 s a receiver may hold goAsync() for a foreground broadcast. */
        const val ARRIVAL_BUDGET_MS = 8_000L
    }
}
