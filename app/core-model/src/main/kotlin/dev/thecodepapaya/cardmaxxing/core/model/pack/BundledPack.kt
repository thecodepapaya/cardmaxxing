package dev.thecodepapaya.cardmaxxing.core.model.pack

/** The files of the data pack this build ships (data-pack.md section 7): `data/pack/` of the repo, on the classpath. */
object BundledPack {
    fun read(file: String): ByteArray {
        val stream = checkNotNull(BundledPack::class.java.classLoader?.getResourceAsStream("pack/$file")) { "pack/$file is not packaged" }
        return stream.use { it.readBytes() }
    }
}
