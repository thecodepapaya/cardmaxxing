package dev.thecodepapaya.cardmaxxing.core.parsing.scrub

import dev.thecodepapaya.cardmaxxing.core.parsing.detect.ForeignCurrency
import dev.thecodepapaya.cardmaxxing.core.ports.Placeholder
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubResult
import dev.thecodepapaya.cardmaxxing.core.ports.ScrubSpan
import dev.thecodepapaya.cardmaxxing.core.ports.Scrubber

/**
 * Rule-based [Scrubber] (D41, D51). Works on the canonical text (template-format.md 5.2) and replaces each sensitive
 * value with a placeholder from template-format.md 9.1, leaving currency prefixes, masking characters, punctuation
 * and wording as they were.
 *
 * Rules run in a fixed priority order; a later rule never touches text an earlier rule already replaced:
 *
 * 1. links, e-mail addresses and UPI ids
 * 2. reference numbers introduced by a keyword (Ref, UPI, RRN, UTR, Txn id, voucher code, ...)
 * 3. phone numbers
 * 4. dates and times, written as `{DATE:fmt}` / `{TIME:fmt}` with the format tokens of template-format.md 7.2, 7.3
 * 5. amounts after or before a currency: `{BAL}` when the nearest preceding keyword is a balance, limit or
 *    outstanding word, else `{AMT}`
 * 6. card and account digits, masked (`XX1234`) or after a card or account keyword; a digit string already
 *    classified elsewhere in the message gets the same class (`SMS BLOCK 1234`)
 * 7. bare decimal amounts, long digit runs and mixed letter-digit codes (`{AMT}`/`{BAL}`, `{REF}`)
 * 8. names and merchants: the payee of a slash-delimited UPI info string (`UPI/P2P/<ref>/<payee>`, where the
 *    `P2P`/`P2M` channel code stays literal), a salutation (`Dear`, `Hi`, `Hello`, `Hey`), `; X credited`, and
 *    text after `at`, `to`, `from`, `by`, `towards`, `on` (upper-case only). After `to`/`from`/`by` a lower-case
 *    payee is accepted too when the sentence is about a transfer (UPI, sent, credited, ...).
 * 9. every remaining number becomes `{NUM}`, and finally every remaining digit of any script does too.
 *
 * Step 9 means the scrubbed text contains no digit outside placeholder names and the fixed UPI channel codes
 * (`P2P`, `P2M`, `P2A`), which is stronger than the "no run of 4 or more ASCII digits" postcondition the pipeline
 * and the API check. Names in free text can still be
 * missed by rules; that is why the user previews the result (D42).
 *
 * Pure and deterministic. Never throws: if a rule fails unexpectedly the scrubber falls back to replacing every
 * digit run with `{NUM}`.
 */
class RuleScrubber : Scrubber {

    override fun scrub(canonicalText: String): ScrubResult =
        try {
            Run(canonicalText).execute()
        } catch (e: RuntimeException) {
            digitsOnlyFallback(canonicalText)
        } catch (e: StackOverflowError) {
            digitsOnlyFallback(canonicalText)
        }

    /** State of one scrub: which characters are already replaced, and the spans so far. */
    private class Run(val text: String) {
        private val taken = BooleanArray(text.length)
        private val spans = mutableListOf<ScrubSpan>()

        fun execute(): ScrubResult {
            atSigns()
            urls()
            keywordRefs()
            phones()
            dates()
            times()
            currencyAmounts()
            instruments()
            bareDecimalAmounts()
            longDigitRefs()
            mixedCodes()
            names()
            remainingNumbers()
            remainingDigits()
            return assemble(text, spans)
        }

        // ------------------------------------------------------------------------------------------ bookkeeping

        fun isFree(start: Int, end: Int): Boolean {
            if (start < 0 || end > text.length || start >= end) return false
            for (i in start until end) if (taken[i]) return false
            return true
        }

        /** Keeps [start, end) as literal text: no later rule may replace it. */
        fun protect(start: Int, end: Int) {
            if (isFree(start, end)) for (i in start until end) taken[i] = true
        }

        fun claim(placeholder: Placeholder, start: Int, end: Int, rendered: String = "{${placeholder.token}}"): Boolean {
            if (!isFree(start, end)) return false
            for (i in start until end) taken[i] = true
            spans += ScrubSpan(placeholder, start, end, rendered)
            return true
        }

        private fun spansOf(vararg kinds: Placeholder): List<ScrubSpan> = spans.filter { it.placeholder in kinds }

        // ------------------------------------------------------------------------------------------ rules

        /** `x@y`: a UPI id unless it looks like an e-mail address outside a UPI context. */
        fun atSigns() {
            for (m in AT_TOKEN.findAll(text)) {
                var end = m.range.last + 1
                while (end > m.range.first && text[end - 1] in TRAILING_PUNCT) end--
                val token = text.substring(m.range.first, end)
                val domain = token.substringAfter('@')
                val looksLikeEmail = EMAIL_DOMAIN.matches(domain)
                val upiContext = UPI_CONTEXT.containsMatchIn(window(m.range.first, 24))
                val kind = if (looksLikeEmail && !upiContext) Placeholder.EMAIL else Placeholder.VPA
                claim(kind, m.range.first, end)
            }
        }

        fun urls() {
            for (m in URL.findAll(text)) {
                var end = m.range.last + 1
                while (end > m.range.first && text[end - 1] in TRAILING_PUNCT) end--
                claim(Placeholder.URL, m.range.first, end)
            }
        }

        fun keywordRefs() {
            for (m in KEYWORD_REF.findAll(text)) {
                val g = m.groups["ref"] ?: continue
                val len = g.range.last - g.range.first + 1
                if (len !in 4..40) continue
                if (followedByNumberContinuation(g.range.last + 1)) continue
                claim(Placeholder.REF, g.range.first, g.range.last + 1)
            }
        }

        fun phones() {
            for (m in PHONE.findAll(text)) {
                if (followedByNumberContinuation(m.range.last + 1)) continue
                claim(Placeholder.PHONE, m.range.first, m.range.last + 1)
            }
        }

        fun dates() {
            for (m in YMD.findAll(text)) {
                val (y, sep, mo, d) = m.destructured
                if (!validMonth(mo) || !validDay(d)) continue
                claimDate(m, "yyyy" + sep + numMonthTok(mo) + sep + dayTok(d))
            }
            for (m in DMY.findAll(text)) {
                val (d, sep, mo, y) = m.destructured
                val fmt = when {
                    validDay(d) && validMonth(mo) -> dayTok(d) + sep + numMonthTok(mo) + sep + yearTok(y)
                    validMonth(d) && validDay(mo) -> numMonthTok(d) + sep + dayTok(mo) + sep + yearTok(y)
                    else -> continue
                }
                claimDate(m, fmt)
            }
            for (m in D_MON_Y.findAll(text)) {
                val d = m.groupValues[1]
                val sep1 = m.groupValues[2]
                val mon = m.groupValues[3]
                val sep2 = m.groupValues[4]
                val y = m.groupValues[5]
                if (!validDay(d)) continue
                val fmt = buildString {
                    append(dayTok(d)).append(sep1).append(nameMonthTok(mon))
                    if (y.isNotEmpty()) append(sep2).append(yearTok(y))
                }
                claimDate(m, fmt)
            }
            for (m in MON_D_Y.findAll(text)) {
                val mon = m.groupValues[1]
                val sep1 = m.groupValues[2]
                val d = m.groupValues[3]
                val sep2 = m.groupValues[4]
                val y = m.groupValues[5]
                if (!validDay(d)) continue
                claimDate(m, nameMonthTok(mon) + sep1 + dayTok(d) + sep2 + yearTok(y))
            }
        }

        private fun claimDate(m: MatchResult, fmt: String) {
            claim(Placeholder.DATE, m.range.first, m.range.last + 1, "{DATE:$fmt}")
        }

        fun times() {
            for (m in TIME.findAll(text)) {
                val h = m.groupValues[1]
                val mm = m.groupValues[2]
                val ss = m.groupValues[3]
                val space = m.groupValues[4]
                val ampm = m.groupValues[5]
                val hour = h.toInt()
                if (mm.toInt() > 59 || (ss.isNotEmpty() && ss.toInt() > 59)) continue
                val twelve = ampm.isNotEmpty() && hour in 1..12
                if (!twelve && hour > 23) continue
                val hourTok = when {
                    twelve -> if (h.length == 2) "hh" else "h"
                    else -> if (h.length == 2) "HH" else "H"
                }
                val fmt = buildString {
                    append(hourTok).append(":mm")
                    if (ss.isNotEmpty()) append(":ss")
                    if (twelve) append(space).append('a')
                }
                // Without a usable AM/PM the span stops after the minutes or seconds; "PM" stays as text.
                val end = if (twelve) m.range.last + 1 else m.groups[3]?.range?.last?.plus(1) ?: (m.groups[2]!!.range.last + 1)
                claim(Placeholder.TIME, m.range.first, end, "{TIME:$fmt}")
            }
        }

        fun currencyAmounts() {
            for (re in listOf(FOREIGN_THEN_NUMBER, CURRENCY_THEN_NUMBER, NUMBER_THEN_CURRENCY, NUMBER_THEN_FOREIGN)) {
                for (m in re.findAll(text)) {
                    val g = m.groups["num"] ?: continue
                    if (followedByNumberContinuation(g.range.last + 1)) continue
                    claim(amountKind(g.range.first), g.range.first, g.range.last + 1)
                }
            }
        }

        /** {BAL} when the nearest keyword before the amount (in the same sentence, after the previous amount) is a balance word. */
        private fun amountKind(start: Int): Placeholder {
            val prevAmountEnd = spansOf(Placeholder.AMT, Placeholder.BAL)
                .filter { it.end <= start }.maxOfOrNull { it.end } ?: 0
            val from = maxOf(sentenceStart(start), prevAmountEnd, start - 60)
            val w = text.substring(from, start)
            val bal = BAL_WORD.findAll(w).lastOrNull()?.range?.first ?: -1
            val amt = AMT_WORD.findAll(w).lastOrNull()?.range?.first ?: -1
            return if (bal > amt) Placeholder.BAL else Placeholder.AMT
        }

        fun instruments() {
            // Masked digits: XX1234, **1234, XXXXXX4417.
            for (m in MASKED_DIGITS.findAll(text)) {
                val g = m.groups["d"] ?: continue
                if (followedByNumberContinuation(g.range.last + 1)) continue
                val kind = maskedKind(m.range.first, g.value.length) ?: continue
                claim(kind, g.range.first, g.range.last + 1)
            }
            // Bare digits right after a card or account keyword: "Card 4821", "Card ending 4821", "BLOCK CC 4821".
            for (m in ISOLATED_SHORT_DIGITS.findAll(text)) {
                if (!isFree(m.range.first, m.range.last + 1)) continue
                if (followedByNumberContinuation(m.range.last + 1)) continue
                val prefix = text.substring(maxOf(0, m.range.first - 40), m.range.first)
                val k = KEYWORD_BEFORE_DIGITS.find(prefix) ?: continue
                val word = k.groupValues[1].lowercase()
                val len = m.value.length
                val kind = when {
                    word in CARD_WORDS && len == 4 -> Placeholder.CARD4
                    word in CARD_WORDS -> continue
                    word == "ending" -> if (len == 4) Placeholder.CARD4 else Placeholder.ACCT
                    else -> Placeholder.ACCT
                }
                claim(kind, m.range.first, m.range.last + 1)
            }
            // The same digits elsewhere in the message: "SMS BLOCK 345 to ...".
            val known = spansOf(Placeholder.CARD4, Placeholder.ACCT)
                .associate { text.substring(it.start, it.end) to it.placeholder }
            if (known.isEmpty()) return
            for (m in ISOLATED_SHORT_DIGITS.findAll(text)) {
                val kind = known[m.value] ?: continue
                if (followedByNumberContinuation(m.range.last + 1)) continue
                claim(kind, m.range.first, m.range.last + 1)
            }
        }

        private fun maskedKind(maskStart: Int, digits: Int): Placeholder? {
            val from = maxOf(sentenceStart(maskStart), maskStart - 40)
            val w = text.substring(from, maskStart)
            val card = CARD_WORD.findAll(w).lastOrNull()?.range?.first ?: -1
            val acct = ACCT_WORD.findAll(w).lastOrNull()?.range?.first ?: -1
            return when {
                acct > card -> if (digits in 3..6) Placeholder.ACCT else null
                digits == 4 -> Placeholder.CARD4
                digits in 3..6 -> Placeholder.ACCT
                else -> null
            }
        }

        fun bareDecimalAmounts() {
            for (m in BARE_DECIMAL.findAll(text)) {
                if (followedByNumberContinuation(m.range.last + 1)) continue
                if (!isFree(m.range.first, m.range.last + 1)) continue
                claim(amountKind(m.range.first), m.range.first, m.range.last + 1)
            }
        }

        fun longDigitRefs() {
            for (m in LONG_DIGITS.findAll(text)) {
                if (followedByNumberContinuation(m.range.last + 1)) continue
                claim(Placeholder.REF, m.range.first, m.range.last + 1)
            }
        }

        fun mixedCodes() {
            for (m in MIXED_CODE.findAll(text)) {
                if (m.value.count { it in '0'..'9' } < 2) continue
                claim(Placeholder.REF, m.range.first, m.range.last + 1)
            }
        }

        fun names() {
            upiInfoPayees()
            for (m in SALUTATION.findAll(text)) {
                val g = m.groups[1] ?: continue
                val name = g.value.trimEnd(' ', '.')
                if (name.lowercase() in GENERIC_SALUTATIONS || name.length < 2) continue
                claim(Placeholder.NAME, g.range.first, g.range.first + name.length)
            }
            for (m in CREDITED_PAYEE.findAll(text)) {
                val g = m.groups[1] ?: continue
                val cand = g.value.trimEnd(' ', '.')
                if (excluded(cand)) continue
                claim(Placeholder.NAME, g.range.first, g.range.first + cand.length)
            }
            for (m in NAME_TRIGGER.findAll(text)) {
                val trigger = m.groupValues[1].lowercase()
                val start = m.range.last + 1
                val end = candidateEnd(start) ?: continue
                val cand = text.substring(start, end)
                if (!acceptCandidate(trigger, cand, transferContext(m.range.first))) continue
                val kind = when (trigger) {
                    "at", "towards", "on" -> Placeholder.MERCHANT
                    else -> if (isUpper(cand) || BUSINESS_WORD.containsMatchIn(cand)) Placeholder.MERCHANT else Placeholder.NAME
                }
                claim(kind, start, end)
            }
        }

        /**
         * `UPI/P2P/612345678901/Sunita Devi/...`, `UPI/P2M/<ref>/ACME STORE`: the channel code stays literal, a
         * reference with digits becomes `{REF}`, and the payee segment becomes `{NAME}` (P2P, P2A) or `{MERCHANT}`
         * (P2M, or an upper-case payee with a business word), whatever its case.
         */
        private fun upiInfoPayees() {
            for (m in UPI_INFO.findAll(text)) {
                val channel = m.groups["ch"]
                if (channel != null) protect(channel.range.first, channel.range.last + 1)
                val ref = m.groups["ref"]!!
                if (ref.value.any { it in '0'..'9' }) claim(Placeholder.REF, ref.range.first, ref.range.last + 1)
                val start = m.range.last + 1
                if (start >= text.length || !isFree(start, start + 1)) continue
                val end = candidateEnd(start, extraStops = "/") ?: continue
                val cand = text.substring(start, end)
                if (cand.count { it.isLetter() } < 2 || excluded(cand)) continue
                val ch = channel?.value?.uppercase()
                val kind = when {
                    ch == "P2M" -> Placeholder.MERCHANT
                    ch == null && isUpper(cand) && BUSINESS_WORD.containsMatchIn(cand) -> Placeholder.MERCHANT
                    else -> Placeholder.NAME
                }
                claim(kind, start, end)
            }
        }

        /** True when the sentence up to [pos] is about moving money, where a lower-case word after `to` is a payee. */
        private fun transferContext(pos: Int): Boolean =
            TRANSFER_WORD.containsMatchIn(text.substring(maxOf(sentenceStart(pos), pos - 120), pos))

        /** End (exclusive, trimmed) of a name starting at [start], or null if there is none or it runs too long. */
        private fun candidateEnd(start: Int, extraStops: String = ""): Int? {
            var i = start
            var stop = -1
            while (i < text.length) {
                val c = text[i]
                if (taken[i]) { stop = i; break }
                if (c in HARD_STOPS || c in extraStops) { stop = i; break }
                if (c == '.' && (i + 1 == text.length || text[i + 1] == ' ')) { stop = i; break }
                if (c == ' ') {
                    if (i + 1 < text.length && text[i + 1] == '-') { stop = i; break }
                    val word = WORD_AT.find(text, i + 1)?.takeIf { it.range.first == i + 1 }?.value
                    if (word != null && word.lowercase() in STOP_WORDS) {
                        val soFar = text.substring(start, i)
                        val connective = word.lowercase() in CONNECTIVES && isUpper(soFar) && (word == "&" || isUpper(word))
                        if (!connective) { stop = i; break }
                    }
                }
                if (i - start >= MAX_NAME_LENGTH) return null
                i++
            }
            if (stop < 0) stop = text.length
            var end = stop
            while (end > start && text[end - 1] in " -.'") end--
            return if (end > start) end else null
        }

        private fun acceptCandidate(trigger: String, cand: String, transfer: Boolean): Boolean {
            if (cand.count { it.isLetter() } < 2) return false
            if (!cand[0].isLetter()) return false
            if (excluded(cand)) return false
            val first = cand.substringBefore(' ').lowercase()
            return when (trigger) {
                "on" -> isUpper(cand) && cand.count { it.isLetter() } >= 3
                "at" -> first !in AT_STOP_FIRST
                "towards" -> true
                else -> cand[0].isUpperCase() || (transfer && first !in LOWER_PAYEE_STOP_FIRST)
            }
        }

        private fun excluded(cand: String): Boolean =
            cand.lowercase().split(' ', '/', '-').any { it in EXCLUDED_WORDS } || cand.lowercase().contains("a/c")

        fun remainingNumbers() {
            for (m in ANY_NUMBER.findAll(text)) claim(Placeholder.NUM, m.range.first, m.range.last + 1)
        }

        /** Safety net: any digit still visible, in any script, is hidden. */
        fun remainingDigits() {
            var i = 0
            while (i < text.length) {
                if (!taken[i] && Character.isDigit(text.codePointAt(i))) {
                    var j = i
                    while (j < text.length && !taken[j] && Character.isDigit(text.codePointAt(j))) j += Character.charCount(text.codePointAt(j))
                    claim(Placeholder.NUM, i, j)
                    i = j
                } else {
                    i++
                }
            }
        }

        // ------------------------------------------------------------------------------------------ helpers

        /** True when position [at] continues a number (a digit, or `.`/`,` followed by a digit). */
        private fun followedByNumberContinuation(at: Int): Boolean {
            if (at >= text.length) return false
            val c = text[at]
            if (c in '0'..'9') return true
            return (c == '.' || c == ',') && at + 1 < text.length && text[at + 1] in '0'..'9'
        }

        private fun window(end: Int, size: Int): String = text.substring(maxOf(0, end - size), end)

        /**
         * Start of the sentence containing [pos]: just after the last ". ", "; ", "! ", "? " before it. A full stop
         * after a short abbreviation (Rs., no., A/c.) does not end a sentence.
         */
        private fun sentenceStart(pos: Int): Int {
            var i = pos - 1
            while (i > 0) {
                val c = text[i - 1]
                if (text[i] == ' ' && (c == ';' || c == '!' || c == '?')) return i + 1
                if (text[i] == ' ' && c == '.') {
                    var k = i - 1
                    while (k > 0 && text[k - 1] != ' ') k--
                    val token = text.substring(k, i - 1)
                    val abbreviation = token.isNotEmpty() && token.length <= 3 && token.all { it.isLetter() || it == '/' }
                    if (!abbreviation) return i + 1
                }
                i--
            }
            return 0
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 60
        const val TRAILING_PUNCT = ".,;:!?)'\""
        const val HARD_STOPS = ",;:()|!?\"[]{}<>*"

        const val MON =
            "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:tember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
        const val NUMBER = "[0-9]{1,3}(?:,[0-9]{2,3})+(?:\\.[0-9]{1,2})?|[0-9]+(?:\\.[0-9]{1,2})?"
        const val CURRENCY =
            "rs\\.?|inr|₹"
        const val SYMBOL = "[\$€£¥]"

        /** A foreign figure, also written the European way (`1.234,56`). */
        const val ANY_AMOUNT = "[0-9]+(?:[.,][0-9]+)*"

        val AT_TOKEN = Regex("""(?<![A-Za-z0-9._%+-])[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]*[A-Za-z0-9]""")
        val EMAIL_DOMAIN = Regex("""[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,}""")
        val UPI_CONTEXT = Regex("""(?i)\b(?:vpa|upi)\b""")
        val URL = Regex("""(?i)\b(?:https?://|www\.)\S+|\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,}/\S*""")

        val KEYWORD_REF = Regex(
            """(?i)\b(?:upi|imps|neft|rtgs|ref(?:erence)?|rrn|utr|txn|trxn|transaction|order|voucher|coupon|code)""" +
                """(?: ?(?:ref(?:erence)?|no|num|number|id|#)\.?)*(?: ?[:#.-])? ?(?<ref>[A-Za-z0-9]*[0-9][A-Za-z0-9]*)(?![A-Za-z0-9])""",
        )

        val PHONE = Regex(
            """(?<![0-9A-Za-z+])(?:(?:\+91|0091)[ -]?[6-9][0-9]{9}|0?[6-9][0-9]{9}|1[89]00[ -]?[0-9]{2,4}[ -]?[0-9]{3,4}""" +
                """|1860[ -]?[0-9]{3}[ -]?[0-9]{4}|0[0-9]{2,4}[ -][0-9]{6,8})(?![0-9])""",
        )

        val YMD = Regex("""(?<![0-9A-Za-z.,])([0-9]{4})([-/.])([0-9]{1,2})\2([0-9]{1,2})(?![0-9A-Za-z])(?![.,/-][0-9])""")
        val DMY = Regex("""(?<![0-9A-Za-z.,])([0-9]{1,2})([-/.])([0-9]{1,2})\2([0-9]{4}|[0-9]{2})(?![0-9A-Za-z])(?![.,/-][0-9])""")
        val D_MON_Y = Regex(
            """(?i)(?<![0-9A-Za-z.,])([0-9]{1,2})([-/ .]?)($MON)(?![A-Za-z])""" +
                """(?:(, |[-/ .']|)([0-9]{4}|[0-9]{2})(?![0-9A-Za-z])(?![.:,][0-9]))?""",
        )
        val MON_D_Y = Regex("""(?i)(?<![A-Za-z])($MON)(\.? | )([0-9]{1,2})(, ?| )([0-9]{4})(?![0-9A-Za-z])""")

        val TIME = Regex(
            """(?<![0-9])([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?(?:( ?)([AaPp][Mm])(?![A-Za-z]))?(?![0-9])(?!:[0-9])""",
        )

        val FOREIGN_THEN_NUMBER = Regex("""(?i)(?:(?<![A-Za-z])(?:${ForeignCurrency.CODE_PATTERN}|try)[.:]?|$SYMBOL) ?(?<num>$ANY_AMOUNT)""")
        val NUMBER_THEN_FOREIGN = Regex("""(?i)(?<![0-9.,A-Za-z])(?<num>$ANY_AMOUNT) ?(?:(?:${ForeignCurrency.CODE_PATTERN})(?![A-Za-z])|$SYMBOL)""")
        val CURRENCY_THEN_NUMBER = Regex("""(?i)(?<![A-Za-z])(?:$CURRENCY) ?(?<num>$NUMBER)""")
        val NUMBER_THEN_CURRENCY = Regex("""(?i)(?<![0-9.,A-Za-z])(?<num>$NUMBER) ?(?:inr|rs\b\.?|rupees)(?![A-Za-z])""")

        val BAL_WORD = Regex("""(?i)\b(?:avl|avbl|avail|available|bal|balance|limit|lmt|outstanding|o/s|closing|ledger)\b""")
        val AMT_WORD = Regex(
            """(?i)\b(?:debited|debit|spent|paid|payment|due|refund|refunded|credited|withdrawn|fee|charged|emi|emis|""" +
                """purchase|txn|transaction|sent|received|reversed|transferred)\b""",
        )

        val MASKED_DIGITS = Regex("""(?<![A-Za-z0-9])(?:[Xx*]+|\.{2,})-?(?<d>[0-9]{3,6})(?![0-9])""")
        val ISOLATED_SHORT_DIGITS = Regex("""(?<![0-9A-Za-z.,])[0-9]{3,6}(?![0-9A-Za-z])""")
        val KEYWORD_BEFORE_DIGITS = Regex(
            """(?i)\b(card|cards|cc|a/c|ac|acct|account|acc|ending)(?:[ .:#-]+(?:no|number|num|ending|ends|end|with|in|is|xx+|\*+))*[ .:#-]*$""",
        )
        val CARD_WORDS = setOf("card", "cards", "cc")
        val CARD_WORD = Regex("""(?i)\b(?:card|cards|cc)\b""")
        val ACCT_WORD = Regex("""(?i)(?:\ba/c|\bac\b|\bacct\b|\baccount\b|\bacc\b)""")

        val BARE_DECIMAL = Regex("""(?<![0-9A-Za-z.,])(?:[0-9]{1,3}(?:,[0-9]{2,3})+|[0-9]+)\.[0-9]{2}(?![0-9])""")
        val LONG_DIGITS = Regex("""(?<![0-9A-Za-z])[0-9]{8,}(?![0-9A-Za-z])""")
        val MIXED_CODE = Regex("""(?<![A-Za-z0-9])(?=[A-Za-z0-9]*[0-9])(?=[A-Za-z0-9]*[A-Za-z])[A-Za-z0-9]{6,40}(?![A-Za-z0-9])""")
        val ANY_NUMBER = Regex("""[0-9]{1,3}(?:,[0-9]{2,3})+(?:\.[0-9]+)?|[0-9]+(?:\.[0-9]+)?""")

        val SALUTATION = Regex("""(?i)\b(?:dear|hi|hello|hey) ([A-Za-z][A-Za-z.' ]{0,40}?)(?=[,:!]| -|$)""")
        val UPI_INFO = Regex(
            """(?i)(?<![A-Za-z])(?:upi|imps|neft)/(?:(?<ch>p2p|p2m|p2a)/)?(?<ref>[A-Za-z0-9]{4,40})/""",
        )
        val TRANSFER_WORD = Regex(
            """(?i)\b(?:upi|vpa|imps|neft|rtgs|sent|send|transferred|transfer|paid|credited|debited|received|remitted)\b""",
        )

        /** First words after `to`/`from`/`by` that start ordinary wording, not a lower-case payee. */
        val LOWER_PAYEE_STOP_FIRST = setOf(
            "a", "an", "any", "anyone", "be", "pay", "avoid", "know", "report", "block", "dispute", "check", "view",
            "get", "other", "another", "registered", "linked", "savings", "current", "receive", "help", "stop",
            "continue", "reach", "contact", "unblock", "raise", "us", "you", "it", "them", "him", "her", "all",
            "date", "today", "verify", "confirm", "login", "log", "change", "update",
        )
        val CREDITED_PAYEE = Regex("""[;,] ([A-Z][A-Za-z.' ]{1,40}?) credited\b""")
        val NAME_TRIGGER = Regex("""(?<![A-Za-z/])(at|At|AT|towards|Towards|TOWARDS|to|To|TO|from|From|FROM|by|By|BY|on|On|ON) """)
        val WORD_AT = Regex("""[A-Za-z/&]+""")
        val BUSINESS_WORD = Regex(
            """(?i)\b(?:pvt|private|ltd|limited|llp|inc|corp|store|stores|shop|mart|cafe|restaurant|hotel|services|""" +
                """enterprises|traders|solutions|technologies|retail|foods|pharmacy|medical|travels|airlines|online|india)\b""",
        )

        val STOP_WORDS = setOf(
            "on", "at", "via", "using", "for", "with", "has", "have", "had", "is", "was", "were", "from", "to", "and",
            "avl", "avbl", "available", "ref", "upi", "txn", "credited", "debited", "dated", "info", "thru", "through",
            "of", "if", "not", "call", "sms", "will", "would", "in", "by", "towards", "as", "rs", "inr", "bal",
            "balance", "limit", "your", "a/c", "ac", "acct", "towards", "&",
        )

        /** Inside an all-caps name these words do not end it: "MARKS AND SPENCER". */
        val CONNECTIVES = setOf("and", "of", "&", "the", "n")

        val EXCLUDED_WORDS = setOf(
            "your", "you", "card", "cards", "acct", "account", "vpa", "upi", "bank", "the", "this", "that", "our",
            "us", "me", "wallet", "neft", "imps", "rtgs", "cheque", "cash", "mobile", "app", "netbanking", "autopay",
            "nach", "mandate", "date", "time", "rs", "inr", "customer", "self", "beneficiary", "atm's",
        )
        val AT_STOP_FIRST = setOf(
            "least", "all", "any", "attractive", "low", "zero", "no", "special", "select", "participating", "a", "an",
            "just", "only", "risk", "par", "once",
        )
        val GENERIC_SALUTATIONS = setOf(
            "customer", "cardholder", "card holder", "cardmember", "card member", "sir", "madam", "sir/madam", "user",
            "member", "valued customer", "client", "patron", "investor", "applicant", "subscriber", "there", "all",
            "team", "friend", "folks", "everyone",
        )

        fun isUpper(s: String): Boolean = s.any { it.isLetter() } && s.none { it.isLowerCase() }

        fun validDay(d: String) = d.toInt() in 1..31
        fun validMonth(m: String) = m.toInt() in 1..12
        fun dayTok(d: String) = if (d.length == 2) "dd" else "d"
        fun numMonthTok(m: String) = if (m.length == 2) "MM" else "M"
        fun yearTok(y: String) = if (y.length == 4) "yyyy" else "yy"

        /** Month name token matching the case as written: Dec -> MMM, DEC -> MON, dec -> mon, December -> MMMM, DECEMBER -> MONTH. */
        fun nameMonthTok(mon: String): String = when {
            mon.length == 3 && mon.all { it.isUpperCase() } -> "MON"
            mon.length == 3 && mon.all { it.isLowerCase() } -> "mon"
            mon.length == 3 -> "MMM"
            mon.all { it.isUpperCase() } -> "MONTH"
            else -> "MMMM"
        }

        fun assemble(text: String, spans: List<ScrubSpan>): ScrubResult {
            val sorted = spans.sortedBy { it.start }
            val out = StringBuilder(text.length)
            var pos = 0
            for (s in sorted) {
                out.append(text, pos, s.start).append(s.text)
                pos = s.end
            }
            out.append(text, pos, text.length)
            return ScrubResult(out.toString(), sorted)
        }

        fun digitsOnlyFallback(text: String): ScrubResult {
            val spans = mutableListOf<ScrubSpan>()
            var i = 0
            while (i < text.length) {
                if (Character.isDigit(text.codePointAt(i))) {
                    var j = i
                    while (j < text.length && Character.isDigit(text.codePointAt(j))) j += Character.charCount(text.codePointAt(j))
                    spans += ScrubSpan(Placeholder.NUM, i, j, "{NUM}")
                    i = j
                } else {
                    i++
                }
            }
            return assemble(text, spans)
        }
    }
}
