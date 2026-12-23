package dev.thecodepapaya.cardmaxxing.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.thecodepapaya.cardmaxxing.data.AppDatabase
import dev.thecodepapaya.cardmaxxing.core.model.ParseStatus
import dev.thecodepapaya.cardmaxxing.core.model.ParsedBy
import dev.thecodepapaya.cardmaxxing.core.model.Paise
import dev.thecodepapaya.cardmaxxing.core.model.Rail
import dev.thecodepapaya.cardmaxxing.core.model.Spend
import kotlinx.coroutines.delay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Test 3: SMS from the emulated modem, through Android's telephony stack, to the app's SmsReceiver (SMS_RECEIVED,
 * BROADCAST_SMS-protected, so only the system can deliver it), into the pipeline and the encrypted database.
 */
@RunWith(AndroidJUnit4::class)
class T3SmsReceiverTest {

    @Before
    fun setUp() = It.blocking {
        It.initTestWorkManager()
        It.grantSmsPermissions()
        It.ensureCatalog()
        It.ensureBaseTemplate()
    }

    @Test
    fun registeredSenderIsStoredAndParsed_unregisteredAndOtpAreNotStored() = It.blocking {
        val run = It.token()
        val unregistered = It.baseSpendSms("SYNTH UNREG $run")
        val promotional = "Exclusive offer $run: spent INR 1,000.00 on NWB Credit Card? Get up to 10% cashback. Apply now."
        val otp = "482913 is your OTP for txn of INR 1,234.50 at SYNTH SHOP $run on NWB Credit Card XX4821. Do not share it."
        val spend = It.baseSpendSms("SYNTH SHOP $run")
        val eventsBefore = It.container.data.events.getAll().size

        // The messages that must be dropped go first; the receiver handles each broadcast as it arrives.
        EmulatorConsole.sendSms(It.UNREGISTERED_SENDER_HEADER, unregistered)
        EmulatorConsole.sendSms(It.PROMO_SENDER_HEADER, promotional)
        EmulatorConsole.sendSms(It.CARD_SENDER_HEADER, otp)
        EmulatorConsole.sendSms(It.CARD_SENDER_HEADER, spend)

        // Registered sender: stored and parsed by the template into the right event.
        val parsed = It.await("the spend SMS to be stored and parsed", 30_000) {
            It.rawWithBody(spend)?.takeIf { it.status == ParseStatus.PARSED }
        }
        assertEquals(It.CARD_SENDER_HEADER, parsed.senderHeader)
        assertEquals(It.CARD_SENDER_KEY, parsed.senderKey)
        assertEquals(ParsedBy.TEMPLATE, parsed.parsedBy)
        assertEquals(It.baseSpendTemplate.id, parsed.templateId)
        val events = It.container.data.events.forRawSms(parsed.id)
        assertEquals(1, events.size)
        val event = events.single() as Spend
        assertEquals(Paise(123_450), event.amount)
        assertEquals(Rail.CARD, event.rail)
        assertEquals("cc:nwb:4821", event.instrumentId.value)
        assertEquals("SYNTH SHOP $run", event.merchantRaw)
        assertTrue(It.container.data.instruments.getAll().any { it.id == event.instrumentId })

        // Give the receiver time to finish the earlier broadcasts too, then check nothing else was stored.
        delay(4_000)
        val all = It.container.data.rawSms.getAll()
        assertNull("unregistered sender stored", all.firstOrNull { it.body == unregistered })
        assertNull("promotional sender stored", all.firstOrNull { it.body == promotional })
        assertNull("OTP stored", all.firstOrNull { it.body == otp })
        assertFalse(all.any { run in it.body && it.body != spend })
        assertEquals("only the spend added events", eventsBefore + 1, It.container.data.events.getAll().size)

        // Stored encrypted: the body is not on disk in plaintext.
        val dbDir = It.app.getDatabasePath(AppDatabase.FILE_NAME).parentFile!!
        val needle = "SYNTH SHOP $run".toByteArray()
        dbDir.listFiles()!!.filter { it.name.startsWith(AppDatabase.FILE_NAME) }.forEach { f ->
            assertFalse("SMS text in plaintext in ${f.name}", f.readBytes().containsSeq(needle))
        }
    }
}

internal fun ByteArray.containsSeq(needle: ByteArray): Boolean {
    outer@ for (i in 0..size - needle.size) {
        for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
        return true
    }
    return false
}
