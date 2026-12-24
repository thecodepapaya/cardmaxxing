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

    /** The normalised id, or null when the header is not a valid sender id. */
    fun normalise(header: String): String? = parse(header)?.key

    /**
     * True when the key has a letter. A key of digits only is a phone number or a numeric short code, never a
     * registered business header, and its messages are not read (phone-data-model.md 8.5).
     */
    fun isBusinessKey(key: String): Boolean = key.any { it in 'A'..'Z' }
}
