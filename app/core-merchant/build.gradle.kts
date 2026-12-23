plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Merchant normalisation and spend categorisation. Pure JVM, deterministic, no network.
// The bundled dictionary is src/main/resources/app/cccompare/core/merchant/merchant-rules.json.
// Tests read the shared contract fixtures through System.getProperty("fixtures.dir"),
// set for every core-* module in the root build.gradle.kts.

dependencies {
    api(project(":core-model"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
