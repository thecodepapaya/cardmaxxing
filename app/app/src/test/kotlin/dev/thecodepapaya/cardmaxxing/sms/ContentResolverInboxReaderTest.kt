package dev.thecodepapaya.cardmaxxing.sms

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ContentResolverInboxReaderTest {
    private var answer: Cursor? = null
    private var asked: List<String>? = null

    private val provider = object : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? {
            asked = projection?.toList()
            return answer
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
    private val reader = ContentResolverInboxReader(RuntimeEnvironment.getApplication().contentResolver)

    @Before
    fun setUp() = ShadowContentResolver.registerProviderInternal("sms", provider)

    @Test
    fun `no cursor is a failed read, an empty one is the end of the inbox`() {
        assertTrue(runCatching { reader.readBatch(0, 10) }.exceptionOrNull() is IllegalStateException)
        answer = MatrixCursor(arrayOf("_id", "address", "body", "date", "date_sent"))
        assertEquals(emptyList<InboxMessage>(), reader.readBatch(0, 10))
    }

    @Test
    fun `the first row of a sender is found from the headers alone`() {
        fun headers() = MatrixCursor(arrayOf("_id", "address")).apply {
            addRow(arrayOf<Any?>(3L, "+919000000001"))
            addRow(arrayOf<Any?>(5L, null))
            addRow(arrayOf<Any?>(8L, "AD-TDWTRB-S"))
            addRow(arrayOf<Any?>(9L, "AD-TDWTRB-S"))
        }
        answer = headers()
        assertEquals(8L, reader.firstRowFrom(20) { "TDWTRB" in it })
        assertEquals("no text is asked for", listOf("_id", "address"), asked)
        answer = headers()
        assertEquals(null, reader.firstRowFrom(20) { "LKSHOR" in it })
        answer = null
        assertEquals("cannot tell: from the beginning", 1L, reader.firstRowFrom(20) { true })
    }
}
