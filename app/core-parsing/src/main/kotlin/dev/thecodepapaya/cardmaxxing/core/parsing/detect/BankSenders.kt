package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import dev.thecodepapaya.cardmaxxing.core.model.serialization.StrictJson
import java.time.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The pack's `bank_senders` part (phone-data-model.md 8.5, D104): the headers the operators' header list registers to
 * card-issuing banks, each under the issuer id the catalog uses for that bank, and the banks' names. It is the floor of
 * the sender directory: what the catalog says about a bank always comes before it ([under]).
 */
class BankSenderList private constructor(
    /** Normalised header to issuer id. */
    val issuers: Map<String, String>,
    /** Issuer id to the bank's name, for a phone whose catalog does not have that bank. */
    val names: Map<String, String>,
) {
    /**
     * The senders known by their bank alone, whose every message is tested: header to issuer id. They are the keys the
     * catalog's [senders] have as promotional, under the catalog's issuer (P89), and what this list adds to that catalog.
     * A bank the catalog gives other senders for is the catalog's alone, so a header the owner retired there, or gave to
     * another issuer, is not brought back by this list. [refused] are senders the phone had learned and the user refused by hiding their card (8.5).
     */
    fun under(senders: Collection<Sender>, refused: Set<String> = emptySet()): Map<String, String> {
        if (senders.isEmpty() && refused.isEmpty()) return issuers
        val (offers, own) = senders.partition { it.kind == SenderKind.PROMOTIONAL }
        val keys = own.mapTo(HashSet()) { it.key }
        val banks = own.mapTo(HashSet()) { it.issuerId }
        return issuers.filter { (key, issuer) -> key !in keys && issuer !in banks && key !in refused } + offers.associate { it.key to it.issuerId }
    }

    @Serializable
    private data class File(@SerialName("as_on") val asOn: String, val format: Int, val issuers: List<Bank>)

    @Serializable
    private data class Bank(val headers: List<String>, val id: String, val name: String)

    companion object {
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,79}")
        private val HEADER = Regex("[A-Z0-9]{2,12}")

        /** No list: every sender in no directory is unknown, and no bank is named. */
        val EMPTY = BankSenderList(emptyMap(), emptyMap())

        /** A list made by hand: issuer id to the bank's name and headers. For tests. */
        fun of(vararg banks: Pair<String, Pair<String, Collection<String>>>): BankSenderList = BankSenderList(
            banks.flatMap { (id, bank) -> bank.second.map { it to id } }.toMap(),
            banks.associate { (id, bank) -> id to bank.first },
        )

        /** Throws [IllegalArgumentException] for a part that breaks any rule of data-pack.md section 2. */
        fun parse(bytes: ByteArray): BankSenderList {
            val file = StrictJson.decode(File.serializer(), bytes)
            require(file.format == 1) { "bank senders: unknown format" }
            require(runCatching { LocalDate.parse(file.asOn).year in 1..9999 }.getOrDefault(false)) { "bank senders: as_on is not a day" }
            StrictJson.requireAscending(file.issuers.map { it.id }, "bank senders: issuer ids")
            val issuers = HashMap<String, String>()
            for (bank in file.issuers) {
                require(ID.matches(bank.id) && bank.name.isNotEmpty() && bank.headers.isNotEmpty()) { "bank senders: a bank without an id, a name or a header" }
                StrictJson.requireAscending(bank.headers, "bank senders: headers of ${bank.id}")
                for (key in bank.headers) {
                    require(HEADER.matches(key) && key.any { it in 'A'..'Z' }) { "bank senders: a bad header of ${bank.id}" }
                    require(issuers.put(key, bank.id) == null) { "bank senders: a header is in two banks" }
                }
            }
            return BankSenderList(issuers, file.issuers.associate { it.id to it.name })
        }
    }
}
