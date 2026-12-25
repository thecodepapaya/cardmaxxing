plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Merchant normalisation and spend categorisation. Pure JVM, deterministic, no network.
// The dictionary is the data pack's merchant_rules part (data/pack/merchant_rules.json, packaged by core-model).
// Tests read the shared contract fixtures through System.getProperty("fixtures.dir"),
// set for every core-* module in the root build.gradle.kts.

dependencies {
    api(project(":core-model"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The real catalog seed, so tests can check every spend category it defines is reachable and every
// eligible_merchants key is what the cleaner produces. Resolved from this module, not the root project.
val catalogSeed: File = projectDir.resolve("../../db/seeds/catalog/catalog_seed.json").canonicalFile
tasks.withType<Test>().configureEach {
    systemProperty("catalog.seed", catalogSeed.absolutePath)
    inputs.file(catalogSeed).withPropertyName("catalogSeed").optional()
}
