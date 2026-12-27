package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.parsing.template.FieldConversion
import dev.thecodepapaya.cardmaxxing.core.parsing.template.Normalization

/**
 * How much of an account's ending a stored message prints (phone-data-model.md 8.7, "One account, several endings"): the
 * message that was read as account 774082 may say only `XX4082`.
 */
object PrintedEnding {
    private val DIGIT_RUN = Regex("(?<![0-9])[0-9]{3,18}(?![0-9])")

    /** The longest part of [ending] that [body] prints, from its masked tails, else from any digit run; null for none. */
    fun of(body: String, ending: String, lexicon: Lexicon): String? {
        val text = Lexicon.fold(Normalization.canonicalText(body))
        return longest(lexicon.maskedTails(text).map { text.substring(it.digits) }, ending)
            ?: longest(DIGIT_RUN.findAll(text).map { it.value }.toList(), ending)
    }

    private fun longest(runs: List<String>, ending: String): String? =
        runs.mapNotNull(FieldConversion::accountSuffix).filter(ending::endsWith).maxByOrNull { it.length }
}
