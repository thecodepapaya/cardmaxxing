package dev.thecodepapaya.cardmaxxing.core.parsing.pipeline

import dev.thecodepapaya.cardmaxxing.core.model.RawSmsId
import java.security.MessageDigest
import java.time.Instant

/** RawSmsId of phone-data-model.md: lower-case hex SHA-256 of "<senderKey>\n<receivedAt epoch millis>\n<body>". */
object RawSmsIds {
    fun of(senderKey: String, receivedAt: Instant, body: String): RawSmsId {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$senderKey\n${receivedAt.toEpochMilli()}\n$body".toByteArray(Charsets.UTF_8))
        val hex = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xff
            hex.append(HEX[v ushr 4]).append(HEX[v and 0x0f])
        }
        return RawSmsId(hex.toString())
    }

    private const val HEX = "0123456789abcdef"
}
