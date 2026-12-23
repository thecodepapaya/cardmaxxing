package app.cccompare.android.it

import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The emulator console, reached from inside the guest at 10.0.2.2 (the host's loopback). `sms send <sender> <text>`
 * makes the emulated modem deliver an inbound SMS, which Android's telephony stack decodes and broadcasts as
 * SMS_RECEIVED to every app holding RECEIVE_SMS, exactly as for a real message. The console accepts an
 * alphanumeric sender such as "AD-NWBCRD".
 *
 * Authentication: the README starts the emulator with an empty console token file (no auth). Alternatively pass
 * `-Pandroid.testInstrumentationRunnerArguments.emulatorConsoleToken=<token>`; the port defaults to 5554
 * (`emulatorConsolePort`).
 */
object EmulatorConsole {
    private val args get() = InstrumentationRegistry.getArguments()

    fun sendSms(sender: String, text: String) {
        require(!text.contains('\n') && !text.contains('\r'))
        val reply = command("sms send $sender $text")
        check(reply.trim().endsWith("OK")) { "console refused sms send: $reply" }
    }

    private fun command(line: String): String {
        val port = args.getString("emulatorConsolePort")?.toInt() ?: 5554
        Socket().use { socket ->
            socket.connect(InetSocketAddress("10.0.2.2", port), 5_000)
            socket.soTimeout = 10_000
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
            val out = socket.getOutputStream()
            fun send(s: String) {
                out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val banner = readUntilOk(reader)
            if (banner.contains("Authentication required")) {
                val token = args.getString("emulatorConsoleToken")
                    ?: error("emulator console needs a token: start the emulator with an empty console token file (README)")
                send("auth $token")
                readUntilOk(reader)
            }
            send(line)
            val reply = readUntilOk(reader)
            send("quit")
            return reply
        }
    }

    private fun readUntilOk(reader: BufferedReader): String {
        val sb = StringBuilder()
        while (true) {
            val l = reader.readLine() ?: break
            sb.appendLine(l)
            if (l.startsWith("OK") || l.startsWith("KO")) break
        }
        return sb.toString()
    }
}
