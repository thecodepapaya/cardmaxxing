package dev.thecodepapaya.cardmaxxing.core.parsing.detect

/** What the header list says about the business a header is registered to (phone-data-model.md 8.5). */
enum class HeaderClass {
    /** A bank, card issuer, lender or payment-account provider by its name. Treated like a header the list lacks. */
    FINANCIAL,

    /** A business whose name says it is none of those: a shop, a school, a hospital, an insurer. Its header founds no card. */
    OTHER,
}

/** Header (normalised key) to class. Null for a key the list does not have or does not class. */
fun interface HeaderClasses {
    fun classOf(key: String): HeaderClass?
}

/**
 * One copy of the header-class file (phone-data-model.md 8.5, "The header-class file"): the headers the operators'
 * list registers to businesses whose name says that they are no bank, card issuer or payment-account provider, and
 * nothing else, no business name. `tools/sender-headers/gen.py` writes it; the same bytes may be packaged in the app or handed over
 * later. The bytes are kept as they are (under 1 MB) with one index entry for every [STRIDE] keys, so a lookup is a
 * binary search and at most [STRIDE] small reads.
 */
class PackedHeaderClasses private constructor(
    /** The date the list is "as on", as the number YYYYMMDD. */
    val listDate: Int,
    /** How many headers the file holds. */
    val size: Int,
    private val bytes: ByteArray,
    private val indexValues: LongArray,
    private val indexOffsets: IntArray,
) : HeaderClasses {
    override fun classOf(key: String): HeaderClass? {
        val wanted = pack(key) ?: return null
        var block = indexValues.binarySearch(wanted)
        if (block >= 0) return HeaderClass.OTHER
        block = -block - 2
        if (block < 0) return null
        var value = indexValues[block]
        var at = indexOffsets[block]
        val end = if (block + 1 < indexOffsets.size) indexOffsets[block + 1] else bytes.size
        // The entry's own key sits at its offset; skip it, then walk the rest of the block.
        at = skip(at)
        while (at < end) {
            var delta = 0L
            var shift = 0
            while (true) {
                val b = bytes[at++].toInt()
                delta = delta or ((b and 127).toLong() shl shift)
                shift += 7
                if (b >= 0) break
            }
            value += delta
            if (value == wanted) return HeaderClass.OTHER
            if (value > wanted) return null
        }
        return null
    }

    private fun skip(from: Int): Int {
        var at = from
        while (bytes[at++] < 0) Unit
        return at
    }

    companion object {
        const val RESOURCE = "sender-headers.bin"
        const val FORMAT = 1
        private val MAGIC = byteArrayOf('C'.code.toByte(), 'M'.code.toByte(), 'S'.code.toByte(), 'H'.code.toByte())
        private const val HEAD = 13
        private const val STRIDE = 64
        private const val MAX_KEY = 12

        /**
         * The packaged copy, read once, on first use: the first message of a sender in no directory. Nothing is read
         * at start-up. A build without the file, or with one this version cannot read, classes nothing, which is the
         * behaviour without a list.
         */
        val bundled: HeaderClasses by lazy {
            val stream = PackedHeaderClasses::class.java.classLoader?.getResourceAsStream(RESOURCE)
            val read = stream?.use { runCatching { read(it.readBytes()) }.getOrNull() }
            read ?: HeaderClasses { null }
        }

        /**
         * Reads a file: `CMSH`, the format version (one byte), the list date as the number YYYYMMDD and the key count
         * (four bytes each, big-endian), then the packed keys, ascending, as LEB128 differences. Anything else throws.
         */
        fun read(bytes: ByteArray): PackedHeaderClasses {
            require(bytes.size >= HEAD && MAGIC.indices.all { bytes[it] == MAGIC[it] }) { "not a sender-headers file" }
            require(bytes[MAGIC.size].toInt() == FORMAT) { "sender-headers file of format ${bytes[MAGIC.size]}, not $FORMAT" }
            val date = int(bytes, MAGIC.size + 1)
            val count = int(bytes, MAGIC.size + 5)
            require(date in 2000_01_01..9999_12_31) { "sender-headers file: no list date" }
            require(count >= 0 && count <= bytes.size - HEAD) { "sender-headers file: the count does not match" }
            val indexValues = LongArray((count + STRIDE - 1) / STRIDE)
            val indexOffsets = IntArray(indexValues.size)
            var at = HEAD
            var value = 0L
            for (n in 0 until count) {
                val start = at
                var delta = 0L
                var shift = 0
                while (true) {
                    require(at < bytes.size && shift < 63) { "sender-headers file: cut short" }
                    val b = bytes[at++].toInt()
                    delta = delta or ((b and 127).toLong() shl shift)
                    shift += 7
                    if (b >= 0) break
                }
                require(delta > 0) { "sender-headers file: keys out of order" }
                value += delta
                require(value > 0) { "sender-headers file: a key too long" }
                if (n % STRIDE == 0) {
                    indexValues[n / STRIDE] = value
                    indexOffsets[n / STRIDE] = start
                }
            }
            require(at == bytes.size) { "sender-headers file: the count does not match" }
            return PackedHeaderClasses(date, count, bytes, indexValues, indexOffsets)
        }

        /** The file for these keys, byte for byte what the generator writes. For tests, and to state the format twice. */
        fun write(keys: Collection<String>, listDate: Int): ByteArray {
            val values = keys.map { requireNotNull(pack(it)) { "not a sender key: $it" } }.toSortedSet()
            val out = java.io.ByteArrayOutputStream()
            out.write(MAGIC)
            out.write(FORMAT)
            for (n in listOf(listDate, values.size)) for (s in 24 downTo 0 step 8) out.write(n ushr s and 255)
            var prev = 0L
            for (v in values) {
                var d = v - prev
                prev = v
                while (d >= 128) {
                    out.write((d and 127 or 128).toInt())
                    d = d ushr 7
                }
                out.write(d.toInt())
            }
            return out.toByteArray()
        }

        private fun int(b: ByteArray, at: Int): Int =
            (b[at].toInt() and 255 shl 24) or (b[at + 1].toInt() and 255 shl 16) or (b[at + 2].toInt() and 255 shl 8) or (b[at + 3].toInt() and 255)

        /** 37 values a character (none, 0-9, A-Z), so keys of different lengths never collide. Null for anything else. */
        private fun pack(key: String): Long? {
            if (key.isEmpty() || key.length > MAX_KEY) return null
            var v = 0L
            for (c in key) {
                val d = when (c) {
                    in '0'..'9' -> c - '0' + 1
                    in 'A'..'Z' -> c - 'A' + 11
                    else -> return null
                }
                v = v * 37 + d
            }
            return v
        }
    }
}

/**
 * The header classes in use: the packaged copy until [offer] is handed a newer one. Everything that asks about a
 * header asks this, so a copy that arrives while the app runs (a later release may download one) takes effect at the
 * next message without a restart. Nothing is read until the first question.
 */
class CurrentHeaderClasses(private val packaged: () -> HeaderClasses = { PackedHeaderClasses.bundled }) : HeaderClasses {
    @Volatile
    private var newer: PackedHeaderClasses? = null

    /** The list date of the copy handed over, or null while the packaged copy is in use. */
    val offeredDate: Int? get() = newer?.listDate

    override fun classOf(key: String): HeaderClass? = (newer ?: packaged()).classOf(key)

    /**
     * Takes [copy] when its list is later than the one in use (the packaged copy's date counts when it has one).
     * Returns whether it was taken. The caller has already checked where the bytes came from.
     */
    @Synchronized
    fun offer(copy: PackedHeaderClasses): Boolean {
        val inUse = newer?.listDate ?: (packaged() as? PackedHeaderClasses)?.listDate ?: 0
        if (copy.listDate <= inUse) return false
        newer = copy
        return true
    }

    companion object {
        /** The one the app uses. */
        val shared = CurrentHeaderClasses()
    }
}
