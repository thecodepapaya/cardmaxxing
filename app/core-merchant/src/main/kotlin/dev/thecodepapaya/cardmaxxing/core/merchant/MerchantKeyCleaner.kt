package dev.thecodepapaya.cardmaxxing.core.merchant

/**
 * Turns the merchant text captured from an SMS into a stable merchant key.
 *
 * The output always has the form phone-data-model.md gives for `MerchantNormaliser.key` (lower case, runs of
 * non-alphanumerics as one space, trimmed), and a plain merchant name maps exactly as that rule says
 * (`Blue Kettle Cafe` -> `blue kettle cafe`). On top of it, noise that varies between messages for the same
 * merchant is removed, so one merchant gets one key:
 *
 * 1. UPI wrappers (`UPI/DR/412345678901/ZENTRO MART/YESB/zentromart@ybl`) are reduced to the payee name, or to the
 *    VPA when no name is printed. A bare VPA keeps its full form as the key (`zentromart ybl`), since a QR code's
 *    VPA is the only stable thing about it.
 * 2. Payment-gateway descriptors (`RAZ*`, `PAYU*`, `CCA*`, `BILLDESK*`, `BD-`, `Razorpay` as a word) are dropped.
 * 3. Web addresses lose `www.` and their top-level domain (`WWW.ZENTROMART.COM` -> `zentromart`).
 * 4. Leading channel words (`POS`, `ECOM`, `UPI`) are dropped.
 * 5. Trailing reference numbers, company forms (`PVT LTD`), cities, state codes and `IN`/`IND`/`INDIA` are dropped.
 *
 * A place is cut only when at least two tokens remain or the rest is a dictionary name (`HOTEL DELHI` stays).
 * A dictionary name is never cut further (`AIR INDIA` keeps `india`), nothing is cut to an empty key, and if
 * cleaning would leave nothing the basic key of the whole input is returned.
 *
 * 6. A key that is, or reduces to, a dictionary name becomes that merchant's one canonical key
 *    ([MerchantRules.canonical]): `AMAZON SELLER SERVICES PVT LTD`, `AMZN MKTP IN` and `AMAZON.IN` all give
 *    `amazon`, the key the catalog's `eligible_merchants` uses.
 *
 * Deterministic and idempotent: `clean(clean(x)) == clean(x)`.
 */
class MerchantKeyCleaner internal constructor(private val c: CompiledRules) {
    constructor(rules: MerchantRules = MerchantRules.bundled()) : this(CompiledRules(rules))

    fun clean(raw: String?): String? {
        val basic = MerchantText.basicKey(raw) ?: return null
        if (c.isKnownName(basic)) return c.canonical(basic)
        var s = MerchantText.fold(raw!!).trim()

        // 1. UPI wrapper or bare VPA.
        unwrapUpi(s)?.let { s = it }
        if (VPA_WHOLE.matches(s)) return MerchantText.basicKey(s) ?: basic
        val withoutVpas = VPA_ANY.replace(s, " ").trim()
        if (MerchantText.basicKey(withoutVpas) != null) s = withoutVpas

        // 2 and 3. Gateways and web addresses, repeated because they can be stacked (`PAYU*WWW.X.COM`).
        var previous: String
        do {
            previous = s
            s = stripGatewayPrefix(s)
            s = stripWeb(s)
        } while (s != previous)

        var tokens = MerchantText.tokens(MerchantText.basicKey(s) ?: return basic).toMutableList()
        tokens = stripGatewayWords(tokens)

        // 4. Leading channel words.
        while (tokens.size > 1 && tokens.first() in c.leadingNoise && !c.isKnownName(tokens.joinToString(" "))) {
            tokens.removeAt(0)
        }

        // 5. Trailing references, company forms and places.
        while (tokens.size > 1) {
            val current = tokens.joinToString(" ")
            if (c.isKnownName(current)) break
            val last = tokens.last()
            if (isReference(last)) {
                tokens.removeAt(tokens.lastIndex)
                continue
            }
            val legalCut = trailingPhrase(tokens, c.legalSuffixes)
            var cut = legalCut ?: trailingPhrase(tokens, c.places) ?: break
            // `air india ltd` ends in the phrase `india ltd`, but cutting only `ltd` reaches a dictionary name.
            for (k in 1 until cut) {
                if (c.isKnownName(tokens.subList(0, tokens.size - k).joinToString(" "))) {
                    cut = k
                    break
                }
            }
            val remaining = tokens.subList(0, tokens.size - cut)
            if (MerchantText.compact(remaining.joinToString(" ")).length < MIN_REMAINING) break
            // A place is cut only when two tokens remain or what remains is a dictionary name, so `HOTEL DELHI`
            // and `SAMPLE IN` keep their place instead of merging with every other `hotel` or `sample`.
            if (legalCut == null && remaining.size < 2 && !c.isKnownName(remaining.joinToString(" "))) break
            tokens = remaining.toMutableList()
        }
        return c.canonical(tokens.joinToString(" ").ifEmpty { null } ?: basic)
    }

    /** The name part of a VPA's local part, for categorising (`cred.rent@axisb` -> `cred rent`). Null if generic. */
    fun vpaName(vpa: String?): String? {
        if (vpa == null) return null
        val local = MerchantText.fold(vpa).substringBefore('@').trim()
        val parts = local.split('.', '_', '-', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !isReference(it) && it !in GENERIC_VPA_TOKENS && !GENERIC_VPA_PREFIX.matches(it) }
            .map { it.trimEnd { ch -> ch.isDigit() } }
            .filter { it.length >= 2 }
        return MerchantText.basicKey(parts.joinToString(" "))
    }

    private fun unwrapUpi(s: String): String? {
        if (!UPI_WRAPPER.containsMatchIn(s)) return null
        val segments = if (s.contains('/')) s.split('/') else s.split('-')
        var vpa: String? = null
        val names = ArrayList<String>()
        for (raw in segments) {
            val seg = raw.trim()
            if (seg.isEmpty()) continue
            if (seg.contains('@')) {
                if (vpa == null) vpa = seg
                continue
            }
            val k = MerchantText.basicKey(seg) ?: continue
            if (k in UPI_NOISE || IFSC.matches(k) || k in BANK_CODES || isReference(MerchantText.compact(k))) continue
            names += seg
        }
        return names.firstOrNull() ?: vpa
    }

    private fun stripGatewayPrefix(s: String): String {
        val m = GATEWAY_PREFIX.find(s) ?: return s
        val word = MerchantText.basicKey(m.groupValues[1]) ?: return s
        val rest = s.substring(m.range.last + 1).trim()
        return if (word in c.gatewayPrefixes && MerchantText.basicKey(rest) != null) rest else s
    }

    private fun stripWeb(s: String): String {
        var out = WWW.replace(s, "")
        out = TLD.replace(out, " ").trim()
        return if (MerchantText.basicKey(out) != null) out else s
    }

    private fun stripGatewayWords(tokens: MutableList<String>): MutableList<String> {
        var t = tokens
        while (t.size > 1 && t.first() in c.gatewayWords) t = t.subList(1, t.size).toMutableList()
        while (t.size > 1 && t.last() in c.gatewayWords) {
            t = t.subList(0, t.size - 1).toMutableList()
            if (t.size > 1 && t.last() == "via") t = t.subList(0, t.size - 1).toMutableList()
        }
        return t
    }

    private fun trailingPhrase(tokens: List<String>, phrases: List<List<String>>): Int? {
        for (p in phrases) {
            if (p.size >= tokens.size) continue
            if (tokens.subList(tokens.size - p.size, tokens.size) == p) return p.size
        }
        return null
    }

    private fun isReference(token: String): Boolean {
        val digits = token.count { it.isDigit() }
        if (digits == 0) return false
        if (digits == token.length) return token.length >= 4
        return token.length >= 6 && digits >= 4
    }

    private companion object {
        const val MIN_REMAINING = 3
        val UPI_WRAPPER = Regex("^\\s*(upi|upiint|upiout|upiar|upiab|upi p2m|upi p2a)\\s*[/:-]")
        val VPA_WHOLE = Regex("^[a-z0-9][a-z0-9._-]*@[a-z][a-z0-9.]*$")
        val VPA_ANY = Regex("[a-z0-9][a-z0-9._-]*@[a-z][a-z0-9.]*")
        val GATEWAY_PREFIX = Regex("^\\s*([a-z][a-z0-9]{0,14})\\s*[*#:/\\\\-]+\\s*")
        val WWW = Regex("^\\s*(https?://)?www\\.")
        val TLD = Regex("\\.(com|co\\.in|in|net|org|io|app|store|shop|co)\\b")
        val IFSC = Regex("^[a-z]{4}0[a-z0-9]{6}$")
        val UPI_NOISE = setOf(
            "upi", "dr", "cr", "p2m", "p2a", "p2p", "payment", "pay", "paid", "collect", "upiint", "upiout",
            "sent", "received", "na", "null", "others", "upi intent", "payment from ph", "pay to", "paying",
        )
        val BANK_CODES = setOf(
            "yesb", "hdfc", "icic", "sbin", "utib", "kkbk", "barb", "punb", "idib", "ubin", "cnrb", "indb", "idfb",
            "fdrl", "payt", "airp", "aubl", "ratn", "ioba", "mahb", "cbin", "kvbl", "sibl", "ucba", "bkid", "jaka",
            "esfb", "hsbc", "scbl", "citi", "dbss", "kark", "csbk", "tmbl", "dlxb", "jsfb", "ujvn", "fino",
        )
        val GENERIC_VPA_TOKENS = setOf(
            "paytm", "paytmqr", "gpay", "googlepay", "phonepe", "ybl", "upi", "merchant", "mer", "pay", "payment",
            "pos", "qr", "bharatpe", "bharatpe90", "bhim", "ok", "biz", "mab", "rzp", "razorpay", "payu", "cf",
            "billdesk", "ccavenue", "pg", "collect",
        )
        val GENERIC_VPA_PREFIX = Regex("^(paytmqr|q|bharatpe|mab|stq|gpay)[0-9a-z]*[0-9][0-9a-z]*$")
    }
}
