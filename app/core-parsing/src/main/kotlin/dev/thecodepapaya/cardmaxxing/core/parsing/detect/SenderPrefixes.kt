package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/**
 * The two letters before a business header, `XY-ABCDEF-Z`: X is the access provider that carried the message and Y its
 * licence service area (Z is the message type, which [SenderKeys.parse] keeps). Both tables are the regulator's, as
 * its header portal prints them (TRAI, smsheader.trai.gov.in, "Query Header", read 2026-12-25; a print is in
 * `tools/sender-headers/source/`; phone-data-model.md 8.5).
 */
data class SenderPrefix(val operatorCode: Char, val areaCode: Char) {
    val operator: String get() = SenderPrefixes.OPERATORS.getValue(operatorCode)
    val area: String get() = SenderPrefixes.AREAS.getValue(areaCode)
}

/**
 * Reads a prefix by the tables. It tells nothing about who sent a message, only which network carried it, so no verdict
 * and no key depends on it: a prefix the tables do not have (a provider licensed later, a digit) is dropped by
 * template-format.md 5.1 exactly like one they have.
 */
object SenderPrefixes {
    val OPERATORS: Map<Char, String> = mapOf(
        'A' to "Bharti Airtel",
        'B' to "Bharat Sanchar Nigam",
        'C' to "Satzilio Telecom",
        'D' to "Aircel",
        'E' to "Reliance Telecom",
        'J' to "Reliance Jio Infocomm",
        'M' to "Mahanagar Telephone Nigam",
        'Q' to "Quadrant Televentures",
        'R' to "Reliance Communications",
        'T' to "Tata Teleservices",
        'V' to "Vodafone Idea",
    )

    val AREAS: Map<Char, String> = mapOf(
        'A' to "Andhra Pradesh",
        'B' to "Bihar",
        'D' to "Delhi",
        'E' to "UP-East",
        'G' to "Gujarat",
        'H' to "Haryana",
        'I' to "Himachal Pradesh",
        'J' to "Jammu & Kashmir",
        'K' to "Kolkata",
        'L' to "Kerala",
        'M' to "Mumbai",
        'N' to "North East",
        'O' to "Orissa",
        'P' to "Punjab",
        'R' to "Rajasthan",
        'S' to "Assam",
        'T' to "Tamil Nadu including Chennai",
        'V' to "West Bengal",
        'W' to "UP-West",
        'X' to "Karnataka",
        'Y' to "Madhya Pradesh",
        'Z' to "Maharashtra",
    )

    /**
     * The prefix of a raw sender id, or null when it has none or its letters are not both in the tables:
     * `AD-NWBANK-S` -> Airtel, Delhi; `NWBANK`, `59-NWBANK` and `AU-NWBANK` -> null.
     */
    fun parse(header: String): SenderPrefix? {
        val s = header.trim { it == ' ' || it == '\t' }
        if (s.length < 4 || s[2] != '-') return null
        val x = s[0].uppercaseChar()
        val y = s[1].uppercaseChar()
        return if (x in OPERATORS && y in AREAS) SenderPrefix(x, y) else null
    }
}
