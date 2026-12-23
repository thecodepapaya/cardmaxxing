package dev.thecodepapaya.cardmaxxing.core.merchant

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The rules-and-dictionary resource that drives merchant cleaning and categorisation. The bundled copy is
 * `merchant-rules.json` next to this class. Category keys are catalog `spend_categories` ids
 * (catalog-schema.md section 2); a merchant entry with category null is a blocker: the name is known to say
 * nothing reliable about the category (a payment app, a gateway, a conglomerate) and stops shorter names and
 * keywords from guessing.
 */
@Serializable
data class MerchantRules(
    val version: Int,
    /** Payment-gateway descriptors stripped from the front when followed by `*`, `#`, `:`, `/`, `\` or `-`. */
    @SerialName("gateway_prefixes") val gatewayPrefixes: List<String>,
    /** Gateway names also stripped when separated by a space only, at the front or the end. */
    @SerialName("gateway_words") val gatewayWords: List<String>,
    /** Single tokens dropped from the front of a key (`pos`, `ecom`, `upi`). */
    @SerialName("leading_noise") val leadingNoise: List<String>,
    /** Company-form suffixes dropped from the end (`pvt ltd`). */
    @SerialName("legal_suffixes") val legalSuffixes: List<String>,
    /** Cities, states and country codes dropped from the end. */
    val places: List<String>,
    /**
     * One key per merchant: canonical dictionary name -> other dictionary names (spellings, legal entities, site
     * names) of the same merchant. The cleaner returns the canonical name for any of them, so the key matches the
     * catalog's `eligible_merchants` (`AMAZON SELLER SERVICES` -> `amazon`). Every name here must be in [merchants],
     * all under one category.
     */
    val canonical: Map<String, List<String>> = emptyMap(),
    val merchants: List<MerchantGroup>,
    val keywords: List<KeywordGroup>,
) {
    @Serializable
    data class MerchantGroup(val category: String?, val names: List<String>)

    @Serializable
    data class KeywordGroup(val category: String, val terms: List<String>)

    /** Every non-null category the rules can produce. */
    val categories: Set<String>
        get() = (merchants.mapNotNull { it.category } + keywords.map { it.category }).toSet()

    companion object {
        const val RESOURCE = "merchant-rules.json"
        /** catalog.schema.json `$defs/key`, the pattern of spend category ids. */
        private val KEY = Regex("^[a-z][a-z0-9_]{0,63}$")
        private val json = Json { ignoreUnknownKeys = false }

        fun parse(text: String): MerchantRules = json.decodeFromString(serializer(), text).also { it.validate() }

        /** The dictionary shipped with the module. Parsed once. */
        fun bundled(): MerchantRules = BUNDLED

        private val BUNDLED: MerchantRules by lazy {
            val stream = MerchantRules::class.java.getResourceAsStream(RESOURCE)
                ?: error("bundled $RESOURCE is missing from the classpath")
            parse(stream.bufferedReader(Charsets.UTF_8).use { it.readText() })
        }
    }

    /** Throws [IllegalArgumentException] for a malformed resource. */
    fun validate() {
        require(version >= 1) { "version must be >= 1" }
        for (c in categories) require(KEY.matches(c) && c == c.lowercase()) { "bad category key '$c'" }
        val byCompact = HashMap<String, String?>()
        for (g in merchants) for (n in g.names) {
            val k = requireNotNull(MerchantText.basicKey(n)) { "blank merchant name in ${g.category}" }
            val c = MerchantText.compact(k)
            if (byCompact.containsKey(c)) {
                require(byCompact[c] == g.category) {
                    "merchant '$n' is listed under both ${byCompact[c]} and ${g.category}"
                }
            }
            byCompact[c] = g.category
        }
        for (g in keywords) for (t in g.terms) {
            requireNotNull(MerchantText.basicKey(t)) { "blank keyword in ${g.category}" }
        }
        val aliasOf = HashMap<String, String>()
        for ((canon, aliases) in canonical) {
            val ck = requireNotNull(MerchantText.basicKey(canon)) { "blank canonical name" }
            require(byCompact.containsKey(MerchantText.compact(ck))) { "canonical '$canon' is not a dictionary name" }
            for (a in aliases) {
                val ak = requireNotNull(MerchantText.basicKey(a)) { "blank alias of '$canon'" }
                val c = MerchantText.compact(ak)
                require(byCompact.containsKey(c)) { "alias '$a' of '$canon' is not a dictionary name" }
                require(byCompact[c] == byCompact[MerchantText.compact(ck)]) {
                    "alias '$a' and canonical '$canon' have different categories"
                }
                val prev = aliasOf.put(c, ck)
                require(prev == null || prev == ck) { "alias '$a' is listed under both '$prev' and '$canon'" }
            }
        }
        for ((canon, _) in canonical) {
            val c = MerchantText.compact(MerchantText.basicKey(canon)!!)
            require(aliasOf[c].let { it == null || it == MerchantText.basicKey(canon) }) {
                "canonical '$canon' is itself an alias of '${aliasOf[c]}'"
            }
        }
        val allNoise = gatewayPrefixes + gatewayWords + leadingNoise + legalSuffixes + places
        for (t in allNoise) requireNotNull(MerchantText.basicKey(t)) { "blank noise token" }
    }
}

/** Indexed form of [MerchantRules], built once per rules object. */
internal class CompiledRules(val rules: MerchantRules) {
    class Name(val key: String, val tokens: List<String>, val compact: String, val category: String?)

    class Term(val tokens: List<String>, val length: Int, val category: String)

    val names: List<Name> = rules.merchants.flatMap { g ->
        g.names.map { n ->
            val k = MerchantText.basicKey(n)!!
            Name(k, MerchantText.tokens(k), MerchantText.compact(k), g.category)
        }
    }.distinctBy { it.key }

    val byKey: Map<String, Name> = names.associateBy { it.key }
    val byCompact: Map<String, Name> = names.associateBy { it.compact }
    val byFirstToken: Map<String, List<Name>> = names.groupBy { it.tokens.first() }

    val terms: List<Term> = rules.keywords.flatMap { g ->
        g.terms.map { t ->
            val k = MerchantText.basicKey(t)!!
            Term(MerchantText.tokens(k), MerchantText.compact(k).length, g.category)
        }
    }
    val termsByFirstToken: Map<String, List<Term>> = terms.groupBy { it.tokens.first() }

    val gatewayPrefixes: Set<String> = rules.gatewayPrefixes.mapNotNull { MerchantText.basicKey(it) }.toSet()
    val gatewayWords: Set<String> = rules.gatewayWords.mapNotNull { MerchantText.basicKey(it) }.toSet()
    val leadingNoise: Set<String> = rules.leadingNoise.mapNotNull { MerchantText.basicKey(it) }.toSet()

    /** Multi-token phrases, longest first, so `india pvt ltd` is tried before `ltd`. */
    val legalSuffixes: List<List<String>> = phrases(rules.legalSuffixes)
    val places: List<List<String>> = phrases(rules.places)

    /** True when [key] (already in key form) is exactly a dictionary name, compared with or without spaces. */
    fun isKnownName(key: String): Boolean = byKey.containsKey(key) || byCompact.containsKey(MerchantText.compact(key))

    /**
     * Compact form -> the one key for that merchant: the canonical name from [MerchantRules.canonical], else the
     * first-listed dictionary name with that compact form (`big basket` and `bigbasket` share one key).
     */
    private val canonicalByCompact: Map<String, String> = HashMap<String, String>().also { m ->
        for (n in names) m.putIfAbsent(n.compact, n.key)
        for ((canon, aliases) in rules.canonical) {
            val ck = MerchantText.basicKey(canon)!!
            m[MerchantText.compact(ck)] = ck
            for (a in aliases) m[MerchantText.compact(MerchantText.basicKey(a)!!)] = ck
        }
    }

    /** The merchant's one key when [key] is a dictionary name, else [key] unchanged. Idempotent. */
    fun canonical(key: String): String = canonicalByCompact[MerchantText.compact(key)] ?: key

    private fun phrases(list: List<String>): List<List<String>> =
        list.mapNotNull { MerchantText.basicKey(it) }.distinct().map { MerchantText.tokens(it) }
            .sortedByDescending { it.size }
}
