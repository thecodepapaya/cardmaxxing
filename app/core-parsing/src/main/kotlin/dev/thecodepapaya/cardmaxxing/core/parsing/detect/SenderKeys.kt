package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization
import dev.thecodepapaya.cardmaxxing.core.ports.SenderHeader

/**
 * Sender headers for the phone's sender filter. Normalisation is template-format.md 5.1 and has one implementation,
 * [Normalization.senderHeader], shared with the template engine, so a message can never be stored under one key and
 * matched under another: `AD-NWBANK-S` -> (`NWBANK`, 'S'), `VM-NWBANK` -> (`NWBANK`, null), `jd-nwbank-x` ->
 * (`NWBANK`, 'X'), `JM-NW-BANK` -> (`NWBANK`, null), `+919000000001` -> invalid.
 */
object SenderKeys {
    /** The key and the suffix letter, or null when the header is not a valid sender id. */
    fun parse(header: String): SenderHeader? = Normalization.senderHeader(header)

    /**
     * The access provider and service area the header's two-letter prefix names, by the regulator's tables, or null
     * when it has no such prefix. Informative only: [parse] drops any two-character prefix, in the tables or not.
     */
    fun prefix(header: String): SenderPrefix? = SenderPrefixes.parse(header)

    /** The normalised id, or null when the header is not a valid sender id. */
    fun normalise(header: String): String? = parse(header)?.key

    /**
     * True when the key has a letter and no run of [PHONE_DIGITS] or more digits. A key of digits only is a phone
     * number or a numeric short code, and one with a long run of digits holds a phone or account number: neither is a
     * registered business header, and its messages are not read, learned or sent (phone-data-model.md 8.5; the server
     * refuses the same keys, server-interfaces.md).
     */
    fun isBusinessKey(key: String): Boolean = key.any { it in 'A'..'Z' } && !LONG_NUMBER.containsMatchIn(key)

    private const val PHONE_DIGITS = 7
    private val LONG_NUMBER = Regex("[0-9]{$PHONE_DIGITS}")
}
