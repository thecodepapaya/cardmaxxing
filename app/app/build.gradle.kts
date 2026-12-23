import java.util.Base64

plugins {
    // AGP 9 compiles Kotlin itself (built-in Kotlin); no org.jetbrains.kotlin.android plugin.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    // JVM screenshots of Compose UI (docs/specs/ui-design.md section 10): ./gradlew :app:recordRoborazziDebug
    alias(libs.plugins.roborazzi)
}

/**
 * Catalog snapshot verification keys (catalog-schema.md section 6, step 2), for BuildConfig.CATALOG_KEYS. Read from
 * the Gradle property ccCatalogKeys, else the environment variable CC_CATALOG_KEYS: `keyId=base64` pairs (raw 32-byte
 * Ed25519 public keys) separated by commas, semicolons or whitespace. List two keys while rotating the signing key.
 *
 * Debug builds default to the published test key (docs/specs/fixtures/catalog/test-signing-key.json), which the
 * scraper's tests and the e2e harness sign with. A release build must be given real keys: packaging one without
 * keys, or with the test key, fails. A malformed value fails every build at once.
 */
class CatalogKeysConfig(val debug: String, val release: String, val releaseProblem: String?)

val catalogKeys: CatalogKeysConfig = run {
    val testKeyId = "test-2026-01"
    val testKey = "rfL/sxersEFvXr6Kdoo4YglODHBHcsRXqV9ZWrHLEbE="
    val configured: String? = ((findProperty("ccCatalogKeys") as String?)
        ?: providers.environmentVariable("CC_CATALOG_KEYS").orNull)?.trim()?.takeIf { it.isNotEmpty() }
    val idPattern = Regex("^[A-Za-z0-9._-]{1,64}$")
    val pairs = LinkedHashMap<String, String>()
    configured?.split(',', ';', ' ', '\n', '\t', '\r')?.map { it.trim() }?.filter { it.isNotEmpty() }?.forEach { item ->
        val eq = item.indexOf('=')
        if (eq <= 0 || eq == item.length - 1) throw GradleException("ccCatalogKeys: '$item' is not keyId=base64")
        val id = item.substring(0, eq)
        val key = item.substring(eq + 1)
        if (!idPattern.matches(id)) throw GradleException("ccCatalogKeys: bad key id '$id'")
        val raw = try {
            Base64.getDecoder().decode(key)
        } catch (e: IllegalArgumentException) {
            throw GradleException("ccCatalogKeys: the key for '$id' is not base64")
        }
        if (raw.size != 32) throw GradleException("ccCatalogKeys: the key for '$id' is not a raw 32-byte Ed25519 public key")
        if (pairs.put(id, key) != null) throw GradleException("ccCatalogKeys: key id '$id' is listed twice")
    }
    val spec = pairs.entries.joinToString(",") { "${it.key}=${it.value}" }
    val releaseProblem = when {
        pairs.isEmpty() ->
            "A release build needs the catalog signing public key(s): set the Gradle property ccCatalogKeys " +
                "(or the environment variable CC_CATALOG_KEYS) to keyId=base64[,keyId2=base64]. See app/README.md."
        pairs.containsKey(testKeyId) || pairs.containsValue(testKey) ->
            "ccCatalogKeys contains the published test key; a release build must not accept it. See app/README.md."
        else -> null
    }
    CatalogKeysConfig(debug = if (pairs.isEmpty()) "$testKeyId=$testKey" else spec, release = spec, releaseProblem = releaseProblem)
}

android {
    namespace = "app.cccompare.android"
    compileSdk {
        version = release(libs.versions.compile.sdk.get().toInt()) {
            minorApiLevel = libs.versions.compile.api.minor.get().toInt()
        }
    }
    buildToolsVersion = libs.versions.build.tools.get()

    defaultConfig {
        applicationId = "app.cccompare.android"
        minSdk = libs.versions.min.sdk.get().toInt()
        targetSdk = libs.versions.target.sdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0"

        // Net package settings (NetBuildConfig). Override with -PccApiBaseUrl=... etc. or in ~/.gradle/gradle.properties;
        // never commit a real token or key. Debug builds talk to a local API on the emulator host by default.
        // All the properties are listed in app/README.md.
        buildConfigField("String", "API_BASE_URL", quoted(prop("ccApiBaseUrl", "http://10.0.2.2:8080")))
        buildConfigField("String", "APP_TOKEN", quoted(prop("ccAppToken", "")))

        // Instrumented tests (src/androidTest, see its README): each test in its own process through the orchestrator.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            // Catalog snapshot keys; the published test key unless ccCatalogKeys / CC_CATALOG_KEYS is set.
            buildConfigField("String", "CATALOG_KEYS", quoted(catalogKeys.debug))
        }
        release {
            // Empty when nothing is configured: packaging the release then fails (checkReleaseCatalogKeys).
            buildConfigField("String", "CATALOG_KEYS", quoted(catalogKeys.release))
            // R8 in full mode (the AGP default; nothing turns it off in gradle.properties): shrink, optimise and obfuscate
            // code, then drop resources nothing references. Keep rules: proguard-rules.pro plus the consumer rules
            // Room, SQLCipher, kotlinx-serialization, WorkManager and ML Kit ship in their AARs.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jvm.target.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jvm.target.get())
    }

    androidResources {
        // The UI is English only; drop the libraries' translations so system text never mixes languages with ours
        // (and resources.arsc shrinks).
        localeFilters += "en"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // ML Kit GenAI Prompt adapter (Gemini Nano through AICore) for the llm package.
    sourceSets {
        named("main") {
            kotlin.srcDir("src/mlkit/kotlin")
            // The shared scrubbed-text rules (docs/specs/scrub-check.md, D68), packaged as the Java resource
            // scrub-check.json and read by net/ScrubbedPayloadGuard. The directory holds only that file.
            resources.srcDir("../../docs/specs/scrub-check")
        }
        // The published catalog test vectors (signed with the test key), read by the instrumented tests as assets.
        named("androidTest") { assets.srcDir("../../docs/specs/fixtures") }
    }

    lint {
        // Also lint the pure-JVM core modules the app ships, so an API newer than minSdk is caught there too.
        checkDependencies = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric (screenshot tests) needs merged resources and the manifest.
        unitTests.isIncludeAndroidResources = true
        // One process per instrumented test, so a test can prove state survives a process restart.
        execution = "ANDROIDX_TEST_ORCHESTRATOR"
    }
}

// Compose compiler stability reports (performance pass), written on every compile to app/build/compose_compiler/:
// app-classes.txt (stability of each class), app-composables.txt (skippability and parameter stability of each
// composable) and <variant>/app-module.json (totals). The .txt files cover only what the last compile recompiled;
// run `./gradlew :app:compileReleaseKotlin --rerun` for a full report. compose-stability.conf declares the immutable
// types from outside this module (java.time, Regex, core-model).
composeCompiler {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
    metricsDestination = layout.buildDirectory.dir("compose_compiler")
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

// Baseline profile: src/main/baseline-prof.txt is merged with the libraries' profiles (Compose ships its own) into
// the APK's assets/dexopt/baseline.prof, and androidx.profileinstaller (on the classpath through Compose and
// Activity) installs it on first launch, so startup and first frames run AOT-compiled code even when sideloaded.
// To replace the hand-written rules with a measured profile, add a com.android.test module applying
// androidx.baselineprofile, record the launch-and-scroll journey on a device, and point this module at it.

// Robolectric runs offline from the android-all jar Gradle resolved (into GRADLE_USER_HOME), never from ~/.m2.
val robolectricRuntime: Configuration by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}

dependencies {
    implementation(project(":core-model"))
    implementation(project(":core-parsing"))
    implementation(project(":core-domain"))
    implementation(project(":core-benefits"))
    implementation(project(":core-merchant"))

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    debugImplementation(libs.compose.ui.tooling)

    // Encrypted database (D33): Room 3 on SQLCipher's SQLiteDriver.
    implementation(libs.room3.runtime)
    ksp(libs.room3.compiler)
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)

    implementation(libs.work.runtime.ktx)

    // On-device LLM (D15): Gemini Nano through ML Kit GenAI Prompt. Inference stays on the phone.
    implementation(libs.mlkit.genai.prompt)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.sqlite.bundled.jvm)

    // Screenshot rendering on the JVM: Roborazzi captures Compose under Robolectric native graphics.
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    debugImplementation(libs.compose.ui.test.manifest)
    robolectricRuntime(libs.robolectric.android.all)

    // Instrumented tests on an emulator (src/androidTest).
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.rules)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.uiautomator)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.work.testing)
    androidTestImplementation(libs.mockwebserver3)
    androidTestUtil(libs.androidx.test.orchestrator)
    androidTestUtil(libs.androidx.test.services)
}

val robolectricDepsDir = layout.buildDirectory.dir("robolectric-deps")
val syncRobolectricDeps = tasks.register<Sync>("syncRobolectricDeps") {
    from(robolectricRuntime)
    into(robolectricDepsDir)
}
tasks.withType<Test>().configureEach {
    dependsOn(syncRobolectricDeps)
    val depsDir = robolectricDepsDir.get().asFile.absolutePath
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", depsDir)
    maxHeapSize = "3g"
}

roborazzi {
    // PNGs land in app/build/outputs/roborazzi (the default).
    outputDir.set(layout.buildDirectory.dir("outputs/roborazzi"))
}

fun prop(name: String, default: String): String = (findProperty(name) as String?) ?: default

// Fail release packaging, not configuration, so debug builds and every variant's unit tests still run without keys.
val checkReleaseCatalogKeys = tasks.register("checkReleaseCatalogKeys") {
    group = "verification"
    description = "Fails when a release build has no catalog signing public key configured (ccCatalogKeys)."
    val problem = catalogKeys.releaseProblem
    doLast { if (problem != null) throw GradleException(problem) }
}
tasks.configureEach {
    if (name == "packageRelease" || name == "packageReleaseBundle" || name == "assembleRelease" || name == "bundleRelease") {
        dependsOn(checkReleaseCatalogKeys)
    }
}

fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
