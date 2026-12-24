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

    private val provider = object : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor? = answer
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
}
