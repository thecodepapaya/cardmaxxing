plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// Tests read the shared contract fixtures through System.getProperty("fixtures.dir"),
// set for every core-* module in the root build.gradle.kts.

// The shared scrubbed-text rules (docs/specs/scrub-check.md, D68), packaged into the jar as the Java resource
// scrub-check.json and read by scrub/ScrubRules. The directory holds only that file.
sourceSets.main { resources.srcDir("../../docs/specs/scrub-check") }

dependencies {
    api(project(":core-model"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
}
