plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

// The data pack the app is built with (data-pack.md section 7): data/pack/, read from the classpath as pack/<file>.
// The one copy in the repo; data/ holds other files that do not belong in the app.
sourceSets.main {
    resources.srcDir("../../data")
    resources.include("pack/**")
}

dependencies {
    api(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
