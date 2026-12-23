package dev.thecodepapaya.cardmaxxing.core.merchant

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The real catalog seed (db/seeds/catalog/catalog_seed.json), read through the "catalog.seed" system property. */
object CatalogSeed {
    private val root: JsonObject by lazy {
        val path = requireNotNull(System.getProperty("catalog.seed")) { "catalog.seed not set" }
        Json.parseToJsonElement(File(path).readText()).jsonObject
    }

    val spendCategories: Set<String> by lazy {
        root.getValue("spend_categories").jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet()
    }

    /** Every `eligible_merchants` key used by any benefit rule. */
    val eligibleMerchants: Set<String> by lazy {
        root.getValue("benefit_rules").jsonArray.flatMap { entry ->
            val rule = entry.jsonObject["rule"]?.jsonObject ?: entry.jsonObject
            rule["eligible_merchants"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
        }.toSet()
    }

    /** Every category id named in a rule's eligible or excluded categories. */
    val categoriesUsedByRules: Set<String> by lazy {
        root.getValue("benefit_rules").jsonArray.flatMap { entry ->
            val rule = entry.jsonObject["rule"]?.jsonObject ?: entry.jsonObject
            listOf("eligible_categories", "excluded_categories").flatMap { f ->
                rule[f]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            }
        }.toSet()
    }
}
