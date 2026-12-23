package dev.thecodepapaya.cardmaxxing.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import dev.thecodepapaya.cardmaxxing.sms.InboxBackfillWorker
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.ReviewReason
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import dev.thecodepapaya.cardmaxxing.core.parsing.pipeline.RawSmsIds
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 4: rows inserted into the emulator's real SMS content provider (content://sms/inbox, as the shell user, which
 * holds WRITE_SMS; the WRITE_SMS app-op is allowed for the inserts) are read by the inbox backfill worker through ContentResolver, with the same sender filter.
 */
@RunWith(AndroidJUnit4::class)
class T4InboxBackfillTest {

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.grantSmsPermissions()
        It.ensureCatalog()
        It.ensureBaseTemplate()
    }

    @Test
    fun backfillReadsTheInboxAndAppliesTheSenderFilter() = It.blocking {
        val run = It.token()
        val base = System.currentTimeMillis() - 3_600_000L
        val matched = Row(It.CARD_SENDER_HEADER, It.baseSpendSms("SYNTH INBOX $run", amount = "2,500.00", card = "4821"), base)
        val unmatched = Row(It.CARD_SENDER_HEADER, "Txn of INR 99.00 done on NWB Credit Card XX4821 at SYNTH KIOSK $run.", base + 1_000)
        val unregistered = Row(It.UNREGISTERED_SENDER_HEADER, It.baseSpendSms("SYNTH OTHER $run"), base + 2_000)
        val promotional = Row(It.PROMO_SENDER_HEADER, "Spent INR 10.00 $run? Shop now for cashback.", base + 3_000)
        val otp = Row(It.CARD_SENDER_HEADER, "551177 is your OTP for txn of INR 99.00 at SYNTH $run. Do not share it.", base + 4_000)
        val rows = listOf(matched, unmatched, unregistered, promotional, otp)
        // The SMS provider silently drops inserts from apps that do not hold the WRITE_SMS app-op (only the default
        // SMS app does); allow it for the shell user for the duration of the inserts.
        val inserted = It.shellScript(
            "appops set com.android.shell WRITE_SMS allow\n" +
                rows.joinToString("\n") { it.insertCommand() } +
                "\nappops set com.android.shell WRITE_SMS default\n",
        )
        android.util.Log.i(It.TAG, "content insert: $inserted")
        val inbox = It.shell("content query --uri content://sms/inbox --projection address:body")
        rows.forEach { r -> assertTrue("row not in the provider: ${r.address}", inbox.contains(r.body)) }

        val visible = dev.thecodepapaya.cardmaxxing.sms.ContentResolverInboxReader(It.app.contentResolver).readBatch(0, 500)
        android.util.Log.i(It.TAG, "inbox as the app reads it: ${visible.map { "${it.rowId}:${it.sms.senderHeader}" }}")
        // Rows written by a non-default SMS app are stored with restricted=1 and hidden from other apps unless bound
        // restricted=0 (and rows the platform flags contains_otp=1 are hidden too); check the app really sees them.
        // The OTP row is the exception: the provider marks it contains_otp=1 and hides it from this app (Android 15+).
        (rows - otp).forEach { r -> assertTrue("app cannot see inbox row ${r.address}", visible.any { it.sms.body == r.body }) }
        android.util.Log.i(It.TAG, "OTP row visible to the app: ${visible.any { it.sms.body == otp.body }}")
        val result = TestListenableWorkerBuilder<InboxBackfillWorker>(It.app).build().doWork()
        assertTrue("backfill worker result: $result", result is ListenableWorker.Result.Success)
        android.util.Log.i(It.TAG, "backfill output: ${(result as ListenableWorker.Result.Success).outputData.keyValueMap}")

        val data = It.container.data
        // Registered sender, template match: stored and parsed, with the inbox's date_sent as the message time.
        val m = data.rawSms.get(RawSmsIds.of(It.CARD_SENDER_KEY, Instant.ofEpochMilli(matched.time), matched.body))
        assertEquals(ParseStatus.PARSED, m?.status)
        assertEquals(ParsedBy.TEMPLATE, m!!.parsedBy)
        assertEquals(Paise(250_000), (data.events.forRawSms(m.id).single() as Spend).amount)
        // Registered sender, likely event, no template: stored and queued; slow stages deferred, nothing uploaded.
        val u = data.rawSms.get(RawSmsIds.of(It.CARD_SENDER_KEY, Instant.ofEpochMilli(unmatched.time), unmatched.body))
        assertEquals(ParseStatus.IN_REVIEW, u?.status)
        assertEquals(ReviewReason.AWAITING_UPLOAD_CONSENT, data.reviewQueue.get(u!!.id)?.reason)
        // Unregistered and promotional senders and the OTP: never stored.
        val all = data.rawSms.getAll()
        assertNull(all.firstOrNull { it.body == unregistered.body })
        assertNull(all.firstOrNull { it.body == promotional.body })
        assertNull(all.firstOrNull { it.body == otp.body })
    }

    private data class Row(val address: String, val body: String, val time: Long) {
        fun insertCommand(): String =
            "content insert --uri content://sms/inbox --bind address:s:${It.shellQuote(address)} " +
                "--bind body:s:${It.shellQuote(body)} --bind date:l:$time --bind date_sent:l:$time --bind read:i:1 --bind type:i:1 --bind seen:i:1 --bind restricted:i:0"
    }
}
