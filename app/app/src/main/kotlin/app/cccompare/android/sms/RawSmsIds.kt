package app.cccompare.android.sms

import app.cccompare.core.model.RawSmsId
import java.security.MessageDigest
import java.time.Instant

/** RawSmsId as phone-data-model.md section 2 defines it. Stable across re-imports of the same message. */
object RawSmsIds {
    /** Lower-case hex SHA-256 of "<senderKey>\n<receivedAt epoch millis>\n<body>". */
    fun of(senderKey: String, receivedAt: Instant, body: String): RawSmsId {
        val input = "$senderKey\n${receivedAt.toEpochMilli()}\n$body"
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            hex.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return RawSmsId(hex.toString())
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
