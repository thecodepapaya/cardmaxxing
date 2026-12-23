package dev.thecodepapaya.cardmaxxing.it

import androidx.test.platform.app.InstrumentationRegistry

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
        check(reply.isNotEmpty() && reply.lines().none { it.startsWith("KO") }) { "console refused sms send: $reply" }
    }

    /**
     * Runs as the shell user with toybox nc: the app's own sockets leave through the emulated Wi-Fi interface, from
     * which the host's loopback (and so the console) is not reachable; the shell's traffic uses the Ethernet one.
     */
    private fun command(line: String): String {
        val port = args.getString("emulatorConsolePort")?.toInt() ?: 5554
        val token = args.getString("emulatorConsoleToken")
        val input = buildString {
            if (token != null) append("auth ").append(token).append("\r\n")
            append(line).append("\r\n").append("quit\r\n")
        }
        val reply = It.shellScript("printf '%s' ${It.shellQuote(input)} | toybox nc -w 5 10.0.2.2 $port\n")
        check(!reply.contains("Authentication required") || token != null) {
            "emulator console needs a token: start the emulator with an empty console token file (README)"
        }
        // The banner and each command end in OK; the reply to our command is the last OK/KO before quit.
        return reply.lines().filter { it.startsWith("OK") || it.startsWith("KO") }.joinToString("\n")
    }
}
