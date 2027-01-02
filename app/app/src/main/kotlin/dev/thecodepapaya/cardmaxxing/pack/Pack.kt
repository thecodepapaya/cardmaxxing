package dev.thecodepapaya.cardmaxxing.pack

import dev.thecodepapaya.cardmaxxing.core.domain.FxRatesTable
import dev.thecodepapaya.cardmaxxing.core.merchant.MerchantRules
import dev.thecodepapaya.cardmaxxing.core.model.catalog.CatalogSnapshot
import dev.thecodepapaya.cardmaxxing.core.model.catalog.LoungeDirectory
import dev.thecodepapaya.cardmaxxing.core.model.catalog.MccTable
import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.model.pack.WalletDirectory
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankNames
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.BankSenderList
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.KnownBanks
import dev.thecodepapaya.cardmaxxing.core.parsing.detect.PackedHeaderClasses
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules
import dev.thecodepapaya.cardmaxxing.core.parsing.template.TemplatesPart
import dev.thecodepapaya.cardmaxxing.net.readCatalog
import java.security.MessageDigest
import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One data pack (data-pack.md section 8): its manifest and its parts' bytes, each part decoded on first use and then kept.
 * Whoever needs several parts for one message or one drawing takes the pack once from [CurrentPack] and uses it to the end.
 */
class Pack private constructor(
    val version: Long,
    val createdAt: Instant,
    val entries: Map<PackPart, PackEntry>,
    private val content: (PackPart) -> ByteArray,
) {
    val catalog: CatalogSnapshot by part(PackPart.CATALOG, ::readCatalog)
    val templates: TemplatesPart by part(PackPart.TEMPLATES, TemplatesPart::parse)
    val merchantRules: MerchantRules by part(PackPart.MERCHANT_RULES, MerchantRules::parse)
    /** Daily rates to the rupee (phone-data-model.md 8.8). */
    val fxRates: FxRatesTable by part(PackPart.FX_RATES, FxRatesTable::parse)
    /** The lounges and the lists that name them (lounges-and-benefits.md section 3). */
    val lounges: LoungeDirectory by part(PackPart.LOUNGES, LoungeDirectory::parse)
    val mcc: MccTable by part(PackPart.MCC, MccTable::parse)
    val bankSenders: BankSenderList by part(PackPart.BANK_SENDERS, BankSenderList::parse)
    val senderHeaders: PackedHeaderClasses by part(PackPart.SENDER_HEADERS, PackedHeaderClasses::read)

    /** The names of the banks this pack knows, as messages print them beside an account (phone-data-model.md 8.7). */
    val bankNames: BankNames by lazy { BankNames(KnownBanks.of(catalog, bankSenders)) }

    /** The only rules that apply while this pack is active (D107). Throws when they cannot be read, and then nothing is sent. */
    val scrubRules: ScrubRules by part(PackPart.SCRUB_RULES, ScrubRules::parse)

    /** The prepaid wallets (data-pack.md section 16). */
    val wallets: WalletDirectory by part(PackPart.WALLETS, WalletDirectory::parse)

    /** The fallback reader over this pack's words (data-pack.md section 17). A pack with the same words has the same one, compiled already. */
    val wording: Wording by part(PackPart.PARSE_RULES) { bytes ->
        val hash = sha256(PackPart.PARSE_RULES)
        lastWording?.takeIf { it.first == hash }?.second ?: Wording(ParseRules.parse(bytes)).also { lastWording = hash to it }
    }

    fun sha256(part: PackPart): String = entries.getValue(part).sha256

    fun bytes(part: PackPart): ByteArray = content(part)

    /** Decodes every part, and throws [PackException] for the first that breaks its rules. */
    fun check(): Pack = apply { listOf(::catalog, ::templates, ::merchantRules, ::fxRates, ::lounges, ::mcc, ::bankSenders, ::senderHeaders, ::scrubRules, ::wallets, ::wording).forEach { it.get() } }

    private fun <T> part(part: PackPart, read: (ByteArray) -> T): Lazy<T> = lazy {
        try {
            read(content(part))
        } catch (e: IllegalArgumentException) {
            throw PackException("part", "${part.id}: ${e.message?.take(200)}", e)
        }
    }

    companion object {
        /** The last [wording] made, by the hash of its words. */
        @Volatile
        private var lastWording: Pair<String, Wording>? = null

        /** The pack of [manifest], once the size and hash of every part hold. [bytes] gives a part's bytes, or null when there are none. */
        suspend fun of(manifest: PackManifest, bytes: suspend (PackPart, PackEntry) -> ByteArray?): Pack {
            val entries = manifest.select()
            val parts = entries.mapValues { (part, entry) ->
                val content = bytes(part, entry) ?: throw PackException("missing_part", "no bytes for ${part.id}")
                if (content.size.toLong() != entry.size) throw PackException("size", "${part.id}: ${content.size} bytes, not ${entry.size}")
                if (sha256(content) != entry.sha256) throw PackException("sha256", "${part.id}: not the bytes that were signed")
                content
            }
            return Pack(manifest.version, manifest.createdAt, entries, parts::getValue)
        }

        /** The pack in the app. Android's check of the app's own signature covers it, so it is unsigned and not hashed again. */
        fun bundled(): Pack {
            val manifest = PackManifest.read(BundledPack.read("manifest.json"))
            return Pack(manifest.version, manifest.createdAt, manifest.select()) { BundledPack.read(it.file) }
        }

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/** The active pack: the bundled one until the stored ones have been looked at ([PackStore.load]), then whichever that chose or a sync installed. */
class CurrentPack(
    /** The pack in the app. One object for the whole process, so what one user of it decoded another does not decode again. */
    val bundled: Pack,
) {
    private val state = MutableStateFlow(bundled)

    /** For screens, which draw again when the pack changes. */
    val flow: StateFlow<Pack> = state.asStateFlow()
    val pack: Pack get() = state.value

    fun switchTo(pack: Pack) {
        state.value = pack
    }

    companion object {
        /** The one the app uses. */
        val shared: CurrentPack by lazy { CurrentPack(Pack.bundled()) }
    }
}
