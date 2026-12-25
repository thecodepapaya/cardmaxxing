package dev.thecodepapaya.cardmaxxing.core.parsing.detect

import dev.thecodepapaya.cardmaxxing.core.model.catalog.Sender
import dev.thecodepapaya.cardmaxxing.core.model.catalog.SenderKind
import java.io.ByteArrayOutputStream

/**
 * One copy of the bank-sender file (phone-data-model.md 8.5, "The bank-sender file", D104): the headers the operators'
 * header list registers to card-issuing banks, each under the issuer id the catalog uses for that bank, and the banks'
 * names. It is the floor of the sender directory: what the catalog says about a bank always comes before it
 * ([under]). `tools/sender-headers/gen.py` writes it; the same bytes may be packaged in the app or handed over later.
 */
class BankSenderList private constructor(
    /** The date the list is "as on", as the number YYYYMMDD; 0 for [EMPTY]. */
    val listDate: Int,
    /** Normalised header to issuer id. */
    val issuers: Map<String, String>,
    /** Issuer id to the bank's name, for a phone whose catalog does not have that bank. */
    val names: Map<String, String>,
) {
    /**
     * What this list adds to a catalog with [senders]: header to issuer id. A bank the catalog gives senders for is the
     * catalog's alone, so a header the owner retired there, or gave to another issuer, is not brought back by a file
     * that ships with the app. [refused] are senders the phone had learned and the user refused by hiding their card (8.5).
     */
    fun under(senders: Collection<Sender>, refused: Set<String> = emptySet()): Map<String, String> {
        if (senders.isEmpty() && refused.isEmpty()) return issuers
        val keys = senders.mapTo(HashSet()) { it.key }
        val banks = senders.filter { it.kind != SenderKind.PROMOTIONAL }.mapTo(HashSet()) { it.issuerId }
        return issuers.filter { (key, issuer) -> key !in keys && issuer !in banks && key !in refused }
    }

    companion object {
        const val RESOURCE = "bank-senders.bin"
        const val FORMAT = 1
        private const val MAGIC = "CMBS"
        private const val MAX_KEY = 12

        /** No list: every sender in no directory is unknown, and no bank is named. */
        val EMPTY = BankSenderList(0, emptyMap(), emptyMap())

        /**
         * The packaged copy, read once, on first use. A build without the file, or with one this version cannot read,
         * has [EMPTY], which is the behaviour without a list.
         */
        val bundled: BankSenderList by lazy {
            readOrEmpty(runCatching { BankSenderList::class.java.classLoader?.getResourceAsStream(RESOURCE)?.use { it.readBytes() } }.getOrNull())
        }

        internal fun readOrEmpty(bytes: ByteArray?): BankSenderList = bytes?.let { runCatching { read(it) }.getOrNull() } ?: EMPTY

        /**
         * Reads a file: `CMBS`, the format version (one byte), the list date as the number YYYYMMDD (four bytes), the
         * issuer count (two) and the header count (four), all big-endian; then per issuer its id and its name (a length
         * byte and UTF-8 each), its number of headers (LEB128) and its packed headers, ascending, as LEB128
         * differences. Anything else throws, so a damaged file gives nothing and never a part.
         */
        fun read(bytes: ByteArray): BankSenderList {
            val file = Reader(bytes)
            require(bytes.size > MAGIC.length && file.text(MAGIC.length) == MAGIC) { "not a bank-senders file" }
            val format = file.byte()
            require(format == FORMAT) { "bank-senders file of format $format, not $FORMAT" }
            val date = file.bigEndian(4)
            require(date in 2000_01_01..9999_12_31) { "bank-senders file: no list date" }
            val banks = file.bigEndian(2)
            val total = file.bigEndian(4)
            val issuers = HashMap<String, String>()
            val names = HashMap<String, String>()
            repeat(banks) {
                val issuer = file.text(file.byte())
                val name = file.text(file.byte())
                require(issuer.isNotBlank() && ':' !in issuer && name.isNotBlank()) { "bank-senders file: an issuer without an id or a name" }
                require(names.put(issuer, name) == null) { "bank-senders file: $issuer twice" }
                var value = 0L
                for (n in 0 until file.leb128()) {
                    val delta = file.leb128()
                    value += delta
                    require(delta > 0 && value > 0) { "bank-senders file: headers out of order" }
                    val key = unpack(value)
                    require(SenderKeys.isBusinessKey(key)) { "bank-senders file: a header that is no business sender" }
                    require(issuers.put(key, issuer) == null) { "bank-senders file: $key twice" }
                }
            }
            require(file.atEnd && issuers.size == total) { "bank-senders file: the count does not match" }
            return BankSenderList(date, issuers, names)
        }

        /** The file for these banks (issuer id to name and headers), byte for byte what the generator writes. For tests, and to state the format twice. */
        fun write(banks: Map<String, Pair<String, Collection<String>>>, listDate: Int): ByteArray {
            val out = ByteArrayOutputStream()
            fun bigEndian(n: Int, size: Int) = (size - 1 downTo 0).forEach { out.write(n ushr (8 * it) and 255) }
            fun leb128(n: Long) {
                var d = n
                while (d >= 128) {
                    out.write((d and 127 or 128).toInt())
                    d = d ushr 7
                }
                out.write(d.toInt())
            }
            out.write(MAGIC.toByteArray())
            out.write(FORMAT)
            bigEndian(listDate, 4)
            bigEndian(banks.size, 2)
            bigEndian(banks.values.sumOf { it.second.toSet().size }, 4)
            for ((issuer, bank) in banks.toSortedMap()) {
                for (text in listOf(issuer, bank.first)) text.toByteArray().let { out.write(it.size); out.write(it) }
                val values = bank.second.map(::pack).toSortedSet()
                leb128(values.size.toLong())
                var prev = 0L
                for (v in values) {
                    leb128(v - prev)
                    prev = v
                }
            }
            return out.toByteArray()
        }

        /** 37 values a character (none, 0-9, A-Z), as in the header-class file. */
        private fun pack(key: String): Long {
            require(key.length in 1..MAX_KEY) { "not a sender key: $key" }
            return key.fold(0L) { v, c ->
                v * 37 + when (c) {
                    in '0'..'9' -> c - '0' + 1
                    in 'A'..'Z' -> c - 'A' + 11
                    else -> throw IllegalArgumentException("not a sender key: $key")
                }
            }
        }

        private fun unpack(value: Long): String {
            val out = StringBuilder()
            var v = value
            while (v > 0) {
                val d = (v % 37).toInt()
                require(d != 0) { "bank-senders file: a header with an empty character" }
                out.append(if (d <= 10) '0' + (d - 1) else 'A' + (d - 11))
                v /= 37
            }
            return out.reverse().toString()
        }
    }

    private class Reader(private val bytes: ByteArray) {
        private var at = 0
        val atEnd: Boolean get() = at == bytes.size

        fun byte(): Int {
            require(at < bytes.size) { "bank-senders file: cut short" }
            return bytes[at++].toInt() and 255
        }

        fun bigEndian(size: Int): Int = (0 until size).fold(0) { n, _ -> n shl 8 or byte() }

        fun text(size: Int): String {
            require(size <= bytes.size - at) { "bank-senders file: cut short" }
            return String(bytes, at, size, Charsets.UTF_8).also { at += size }
        }

        fun leb128(): Long {
            var n = 0L
            var shift = 0
            while (true) {
                require(shift < 63) { "bank-senders file: a number too long" }
                val b = byte()
                n = n or ((b and 127).toLong() shl shift)
                shift += 7
                if (b < 128) return n
            }
        }
    }
}

/**
 * The bank-sender list in use: the packaged copy until [offer] is handed a newer one. The sender directory asks for
 * [list] each time it is brought up to date, which is before every message, so a copy that arrives while the app runs (a
 * later release may download one) takes effect at the next message. Nothing is read until the first question.
 */
class CurrentBankSenders(private val packaged: () -> BankSenderList = { BankSenderList.bundled }) {
    @Volatile
    private var newer: BankSenderList? = null

    val list: BankSenderList get() = newer ?: packaged()

    /** The name of the bank with [issuerId], for a phone whose catalog does not have it; null when this list has not either. */
    fun nameOf(issuerId: String): String? = list.names[issuerId]

    /** Takes [copy] when its list is later than the one in use. Returns whether it was taken. The caller has already checked where the bytes came from. */
    @Synchronized
    fun offer(copy: BankSenderList): Boolean {
        if (copy.listDate <= list.listDate) return false
        newer = copy
        return true
    }

    companion object {
        /** The one the app uses. */
        val shared = CurrentBankSenders()
    }
}
