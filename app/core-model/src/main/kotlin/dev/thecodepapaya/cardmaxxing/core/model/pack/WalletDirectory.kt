package dev.thecodepapaya.cardmaxxing.core.model.pack

import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson.requireAscending
import kotlinx.serialization.Serializable

/**
 * The pack's `wallets` part (data-pack.md section 16, P95): prepaid wallets such as a shop's own balance. Their messages
 * print no masked ending, so a wallet is known by the header that sent the message together with the words that name it.
 */
class WalletDirectory private constructor(providers: List<Provider>) {
    /** A wallet: [phrases] are the lower-case words its messages name it by. */
    @Serializable
    data class Provider(val id: String, val name: String, val headers: List<String>, val phrases: List<String>)

    private val byHeader: Map<String, List<Provider>> =
        providers.flatMap { p -> p.headers.map { it to p } }.groupBy({ it.first }, { it.second })

    /** Every header a wallet's messages come from. */
    val headers: Set<String> get() = byHeader.keys

    /** Every wallet the normalised header [headerKey] sends for. That alone names none: a shop sends offers and codes too. */
    fun providersFor(headerKey: String): List<Provider> = byHeader[headerKey].orEmpty()

    /** The one wallet of [headerKey] that [text] names, as whole words whatever their case and the marks between them. Null when it names none, or several. */
    fun match(headerKey: String, text: String): Provider? {
        val providers = providersFor(headerKey)
        if (providers.isEmpty()) return null
        val words = text.lowercase().replace(NOT_IN_WORD, " ")
        return providers.filter { p -> p.phrases.any { within(it, words) } }.singleOrNull()
    }

    @Serializable
    private data class File(val format: Int, val providers: List<Provider>)

    companion object {
        private const val MAX_PROVIDERS = 200
        private const val MAX_LIST = 32
        private val LENGTH = 1..40
        private val ID = Regex("[a-z0-9]+(-[a-z0-9]+)*")
        private val NAME = Regex("[!-~]+( [!-~]+)*")
        private val HEADER = Regex("[A-Z0-9]{2,12}")
        private val PHRASE = Regex("[a-z0-9]+( [a-z0-9]+)*")
        private val NOT_IN_WORD = Regex("[^\\p{L}\\p{M}\\p{N}]+")

        /** Words anybody's offer prints. A phrase of these alone names no wallet and is refused; the schema has the same list. */
        private val GENERAL = (
            "a account amount and available avl bal balance bonus card cash cashback credit credited credits debit debited for from gift " +
                "in inr is money my of offer online pay payment payments prepaid refund reward rewards rs the to upi using wallet wallets with your"
            ).split(' ').toSet()

        /** A phone without the list. */
        val NONE = WalletDirectory(emptyList())

        /** Throws [IllegalArgumentException] for a part that breaks any rule of data-pack.md section 16. */
        fun parse(bytes: ByteArray): WalletDirectory {
            val file = StrictJson.decode(File.serializer(), bytes)
            require(file.format == 1) { "wallets: unknown format" }
            require(file.providers.size <= MAX_PROVIDERS) { "wallets: too many providers" }
            requireAscending(file.providers.map { it.id }, "wallets: provider ids")
            for (p in file.providers) {
                require(p.id.length in LENGTH && ID.matches(p.id)) { "wallets: a bad id" }
                require(p.name.length in LENGTH && NAME.matches(p.name)) { "wallets: ${p.id} has a bad name" }
                require(p.headers.size in 1..MAX_LIST && p.phrases.size in 1..MAX_LIST) { "wallets: ${p.id} has no headers or phrases, or too many" }
                require(p.headers.all { h -> HEADER.matches(h) && h.any { it in 'A'..'Z' } }) { "wallets: ${p.id} has a bad header" }
                require(p.phrases.all(::namesAWallet)) { "wallets: ${p.id} has a bad phrase" }
                requireAscending(p.headers, "wallets: headers of ${p.id}")
                requireAscending(p.phrases, "wallets: phrases of ${p.id}")
            }
            for (a in file.providers) for (b in file.providers) {
                require(a === b || a.phrases.none { phrase -> b.phrases.any { within(phrase, it) } }) { "wallets: a phrase of ${a.id} is in one of ${b.id}" }
            }
            return WalletDirectory(file.providers)
        }

        private fun namesAWallet(phrase: String): Boolean =
            phrase.length in 4..LENGTH.last && PHRASE.matches(phrase) && phrase.any { it in 'a'..'z' } && phrase.split(' ').any { it !in GENERAL }

        private fun within(phrase: String, words: String): Boolean = " $phrase " in " $words "
    }
}
