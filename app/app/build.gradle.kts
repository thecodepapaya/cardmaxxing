import com.android.build.api.variant.FilterConfiguration
import groovy.json.JsonSlurper
import java.net.URI
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Properties

plugins {
    // AGP 9 compiles Kotlin itself (built-in Kotlin); no org.jetbrains.kotlin.android plugin.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    // JVM screenshots of Compose UI (docs/specs/ui-design.md section 10): ./gradlew :app:recordRoborazziDebug
    alias(libs.plugins.roborazzi)
}

// ---------------------------------------------------------------------------------------------------------------------
// LOCAL OR PRODUCTION: the one switch for debug builds. Change it, then build and run again.
//
//   ApiTarget.LOCAL       the dev stack on this machine (dev/dev.sh up, or the VS Code tasks), seen from the emulator
//   ApiTarget.PRODUCTION  the server named by the Gradle properties ccApiBaseUrl, ccAppToken and ccCatalogKeys
//
// Release builds ignore it: they always use the properties, and packaging fails if ccApiBaseUrl is missing or local.
// After switching, erase the app's data (dev/dev.sh app-reset): the two servers number their packs separately.
// ---------------------------------------------------------------------------------------------------------------------
val debugApiTarget = ApiTarget.LOCAL

enum class ApiTarget { LOCAL, PRODUCTION }

/** What the dev stack serves with (dev/compose.yaml). Published development values; LocalStackContractTest compares. */
val localApiBaseUrl = "http://10.0.2.2:8080"
val localAppToken = "cardmaxxing-local-dev-app-token-not-a-secret"
val localCatalogKeys = "test-2026-01=rfL/sxersEFvXr6Kdoo4YglODHBHcsRXqV9ZWrHLEbE="

/** Why [url] cannot be the production API, or null. NetBuildConfig refuses the same hosts again at run time. */
fun productionUrlProblem(url: String): String? {
    val hint = "Set the Gradle property ccApiBaseUrl to the production https URL. See app/README.md."
    if (url.isBlank()) return "ccApiBaseUrl is not set. $hint"
    val uri = runCatching { URI(url) }.getOrNull()
    val host = uri?.host?.lowercase()?.removeSurrounding("[", "]")?.trimEnd('.')
    return when {
        host.isNullOrEmpty() -> "ccApiBaseUrl '$url' has no host. $hint"
        uri.scheme != "https" -> "ccApiBaseUrl '$url' is not https. $hint"
        host == "localhost" || host.endsWith(".localhost") || host.startsWith("127.") || host == "::1" ||
            host == "0.0.0.0" || host == "10.0.2.2" -> "ccApiBaseUrl '$url' is a local address. $hint"
        else -> null
    }
}

/**
 * Verification keys of the data pack (docs/specs/data-pack.md section 3), for BuildConfig.CATALOG_KEYS. Read from
 * the Gradle property ccCatalogKeys, else the environment variable CC_CATALOG_KEYS: `keyId=base64` pairs (raw 32-byte
 * Ed25519 public keys) separated by commas, semicolons or whitespace. List two keys while rotating the signing key.
 *
 * Used by release builds and by debug builds targeting PRODUCTION: packaging either without keys, or with the
 * published test key (docs/specs/fixtures/catalog/test-signing-key.json), fails. A LOCAL debug build always uses the
 * test key, which the dev stack, the scraper's tests and the e2e harness sign with. A malformed value fails every
 * build at once.
 */
class CatalogKeysConfig(val spec: String, val problem: String?)

val catalogKeys: CatalogKeysConfig = run {
    val (testKeyId, testKey) = localCatalogKeys.split('=', limit = 2)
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
    val problem = when {
        pairs.isEmpty() ->
            "This build needs the catalog signing public key(s): set the Gradle property ccCatalogKeys " +
                "(or the environment variable CC_CATALOG_KEYS) to keyId=base64[,keyId2=base64]. See app/README.md."
        pairs.containsKey(testKeyId) || pairs.containsValue(testKey) ->
            "ccCatalogKeys contains the published test key; only a LOCAL debug build accepts it. See app/README.md."
        else -> null
    }
    CatalogKeysConfig(spec, problem)
}

/**
 * Release signing (app/README.md, "Release signing"). Read from the gitignored app/key.properties when it exists, else
 * from the environment (CI): CC_KEYSTORE_FILE, CC_KEYSTORE_PASSWORD, CC_KEY_ALIAS, CC_KEY_PASSWORD. The two are never
 * mixed. A relative keystore path starts at the root project (app/). [problem] says why a release cannot be signed;
 * packaging one then fails (checkReleaseSigning). There is no fallback to the debug key. Messages never hold a value.
 */
class ReleaseSigning(val storeFile: File?, val storePassword: String, val keyAlias: String, val keyPassword: String, val problem: String?)

val releaseSigning: ReleaseSigning = run {
    val names = linkedMapOf(
        "storeFile" to "CC_KEYSTORE_FILE",
        "storePassword" to "CC_KEYSTORE_PASSWORD",
        "keyAlias" to "CC_KEY_ALIAS",
        "keyPassword" to "CC_KEY_PASSWORD",
    )
    // Through a provider, so the configuration cache is invalidated when the file appears, changes or goes away.
    val fileText: String? = providers.fileContents(rootProject.layout.projectDirectory.file("key.properties")).asText.orNull
    val values: Map<String, String> = if (fileText != null) {
        val properties = Properties().apply { load(fileText.reader()) }
        names.keys.associateWith { properties.getProperty(it).orEmpty().trim() }
    } else {
        names.mapValues { (_, env) -> providers.environmentVariable(env).orNull.orEmpty().trim() }
    }
    val missing = names.filterKeys { values.getValue(it).let { value -> value.isEmpty() || value == "CHANGE_ME" } }
    val storeFile = values.getValue("storeFile").takeIf { it.isNotEmpty() }?.let { rootProject.file(it) }
    val hint = "See \"Release signing\" in app/README.md."
    val problem = when {
        missing.size == names.size ->
            "Release signing is not configured. Create app/key.properties from app/key.properties.example, or set the " +
                "environment variables ${names.values.joinToString()}. A release is never signed with the debug key. $hint"
        missing.isNotEmpty() && fileText != null -> "app/key.properties does not set ${missing.keys.joinToString()}. $hint"
        missing.isNotEmpty() -> "Release signing: the environment does not set ${missing.values.joinToString()}. $hint"
        values.getValue("keyAlias").equals("androiddebugkey", ignoreCase = true) ->
            "Release signing names the Android debug key; a release needs its own. $hint"
        storeFile?.isFile != true -> "Release signing: there is no keystore at $storeFile. $hint"
        else -> null
    }
    ReleaseSigning(storeFile, values.getValue("storePassword"), values.getValue("keyAlias"), values.getValue("keyPassword"), problem)
}

/**
 * The ABIs the native libraries ship (SQLCipher and androidx.graphics.path), each with what its APK adds to the version
 * code. A release APK's code is versionCode * 10 plus this; the universal APK and the bundle add 0. So a phone can move
 * from the universal APK to its own ABI's, and from either to any APK of the next version.
 */
val apkAbis = linkedMapOf("armeabi-v7a" to 1, "arm64-v8a" to 2, "x86" to 3, "x86_64" to 4)

/**
 * False when this Gradle run is asked for an app bundle: with resource shrinking on, AGP cannot build one while it also
 * builds several APKs (https://issuetracker.google.com/402800800). A bundle is split when it is delivered and loses
 * nothing. This has to be known before there is a task graph, so it goes by the requested names; the check below then
 * looks at the tasks that will really run, however they were asked for (abbreviated names, other tasks' dependencies).
 */
val splitApks: Boolean = gradle.startParameter.taskNames.map { it.substringAfterLast(':') }.none { it == "bundle" || it == "bundleRelease" }

gradle.taskGraph.whenReady {
    val apks = hasTask("${project.path}:packageRelease")
    val bundle = hasTask("${project.path}:packageReleaseBundle")
    if (apks && bundle) {
        // Would quietly leave out the per-ABI APKs.
        throw GradleException("Build the release APKs and the app bundle in two Gradle runs: assembleRelease, then bundleRelease. See app/README.md.")
    }
    if (bundle && splitApks) throw GradleException("Ask for the app bundle by its full task name: bundleRelease. See app/README.md.")
    if (apks && !splitApks) throw GradleException("Ask for the release APKs in a run without a bundle task. See app/README.md.")
}

android {
    namespace = "dev.thecodepapaya.cardmaxxing"
    compileSdk {
        version = release(libs.versions.compile.sdk.get().toInt()) {
            minorApiLevel = libs.versions.compile.api.minor.get().toInt()
        }
    }
    buildToolsVersion = libs.versions.build.tools.get()

    defaultConfig {
        applicationId = "dev.thecodepapaya.cardmaxxing"
        minSdk = libs.versions.min.sdk.get().toInt()
        targetSdk = libs.versions.target.sdk.get().toInt()
        versionCode = 10
        versionName = "0.1.9"

        // Instrumented tests (src/androidTest, see its README): each test in its own process through the orchestrator.
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (releaseSigning.problem == null) {
            create("release") {
                storeFile = releaseSigning.storeFile
                storePassword = releaseSigning.storePassword
                keyAlias = releaseSigning.keyAlias
                keyPassword = releaseSigning.keyPassword
            }
        }
    }

    // Net package settings (NetBuildConfig). The production values come from -PccApiBaseUrl=... etc. or
    // ~/.gradle/gradle.properties (listed in app/README.md); never commit a real token or key.
    buildTypes {
        debug {
            val local = debugApiTarget == ApiTarget.LOCAL
            buildConfigField("String", "API_TARGET", quoted(debugApiTarget.name))
            buildConfigField("String", "API_BASE_URL", quoted(if (local) localApiBaseUrl else prop("ccApiBaseUrl", "")))
            buildConfigField("String", "APP_TOKEN", quoted(if (local) localAppToken else prop("ccAppToken", "")))
            buildConfigField("String", "CATALOG_KEYS", quoted(if (local) localCatalogKeys else catalogKeys.spec))
        }
        release {
            // debugApiTarget plays no part here. Empty when nothing is configured: packaging the release then fails
            // (checkReleaseApiBaseUrl, checkReleaseAppToken, checkReleaseCatalogKeys). The same goes for a missing
            // signing config (checkReleaseSigning).
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("String", "API_TARGET", quoted(ApiTarget.PRODUCTION.name))
            buildConfigField("String", "API_BASE_URL", quoted(prop("ccApiBaseUrl", "")))
            buildConfigField("String", "APP_TOKEN", quoted(prop("ccAppToken", "")))
            buildConfigField("String", "CATALOG_KEYS", quoted(catalogKeys.spec))
            // R8 in full mode (the AGP default; nothing turns it off in gradle.properties): shrink, optimise and obfuscate
            // code, then drop resources nothing references. Keep rules: proguard-rules.pro plus the consumer rules
            // Room, SQLCipher, kotlinx-serialization, WorkManager and ML Kit ship in their AARs.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    // Release APKs: one per ABI plus a universal one, unless this run builds a bundle (splitApks). The DSL has no
    // per-build-type switch, so androidComponents below turns the ABI outputs off again for debug.
    splits {
        abi {
            isEnable = splitApks
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64") // each needs its entry in apkAbis
            isUniversalApk = true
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
        named("main") { kotlin.srcDir("src/mlkit/kotlin") }
        // The published test packs (signed with the test key), read by the instrumented tests as assets.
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

androidComponents {
    // Debug stays one APK for every ABI, at the path dev/, CI and the test instructions use.
    onVariants(selector().withBuildType("debug")) { variant ->
        variant.outputs.forEach { output ->
            if (output.filters.isEmpty()) output.outputFileName.set("app-debug.apk") else output.enabled.set(false)
        }
    }
    // cardmaxxing-<versionName>-<abi or "universal">.apk in app/build/outputs/apk/release/.
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters.firstOrNull { it.filterType == FilterConfiguration.FilterType.ABI }?.identifier
            val base = output.versionCode.get()
            output.versionCode.set(base * 10 + (abi?.let(apkAbis::getValue) ?: 0))
            output.outputFileName.set(output.versionName.map { "cardmaxxing-$it-${abi ?: "universal"}.apk" })
        }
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
    // The real catalog seed, so tests can check the Spend colours and preview data against its spend categories.
    systemProperty("catalog.seed", projectDir.resolve("../../db/seeds/catalog/catalog_seed.json").canonicalPath)
    // The dev stack, so a test can check that a LOCAL debug build matches what it serves with.
    val devCompose = projectDir.resolve("../../dev/compose.yaml").canonicalFile
    inputs.files(devCompose).withPropertyName("devCompose")
    systemProperty("dev.compose", devCompose.path)
    // The shared contract fixtures, so a changed one runs the tests again instead of taking a cached result.
    inputs.dir(projectDir.resolve("../../docs/specs/fixtures")).withPropertyName("specFixtures").withPathSensitivity(PathSensitivity.RELATIVE)
    // The signing template and the ignore rules, so a test can check that no secret is, or could be, committed.
    val signingTemplate = rootProject.file("key.properties.example")
    val gitignore = projectDir.resolve("../../.gitignore").canonicalFile
    inputs.files(signingTemplate, gitignore).withPropertyName("signingFiles")
    systemProperty("signing.template", signingTemplate.path)
    systemProperty("repo.gitignore", gitignore.path)
    systemProperty("robolectric.offline", "true")
    systemProperty("robolectric.dependency.dir", depsDir)
    maxHeapSize = "3g"
}

roborazzi {
    // PNGs land in app/build/outputs/roborazzi (the default).
    outputDir.set(layout.buildDirectory.dir("outputs/roborazzi"))
}

fun prop(name: String, default: String): String = (findProperty(name) as String?) ?: default

// Fail packaging, not configuration, so the IDE sync and every variant's unit tests still run without the properties.
fun failingCheck(name: String, about: String, problem: String?) = tasks.register(name) {
    group = "verification"
    description = about
    doLast { if (problem != null) throw GradleException(problem) }
}
val checkReleaseCatalogKeys = failingCheck(
    "checkReleaseCatalogKeys",
    "Fails when a release build has no real catalog signing public key configured (ccCatalogKeys).",
    catalogKeys.problem,
)
/**
 * A release ships only parts that production signed (docs/specs/data-pack.md section 7): data/pack/manifest.json matches
 * the files beside it, and its version, time and every entry are in data/production-pack.json, the signed file as the
 * live API served it, which verifies with a key of ccCatalogKeys.
 */
abstract class CheckReleasePack : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val pack: DirectoryProperty

    @get:Internal
    abstract val production: RegularFileProperty

    /** keyId=base64, separated by commas. */
    @get:Input
    abstract val keys: Property<String>

    @TaskAction
    fun check() {
        val dir = pack.get().asFile
        val bundled = JsonSlurper().parse(dir.resolve("manifest.json")) as Map<*, *>
        val entries = (bundled["parts"] as List<*>).map { it as Map<*, *> }
        val files = PARTS.associateBy { it.substringBefore('.') }
        val here = dir.walk().filter { it.isFile }.map { it.relativeTo(dir).path }.toSet() - "manifest.json"
        if (here != PARTS.toSet()) fail("data/pack holds other files than the eleven parts: ${(here - PARTS.toSet()) + (PARTS.toSet() - here)}")
        if (entries.map { it["name"] } != files.keys.toList()) fail("data/pack/manifest.json does not name the eleven parts")
        val stale = entries.filterNot { entry ->
            val file = dir.resolve(files.getValue(entry["name"] as String))
            file.length() == (entry["size"] as Number).toLong() && sha256(file.readBytes()).toHex() == entry["sha256"]
        }
        if (stale.isNotEmpty()) fail("data/pack/manifest.json does not match ${names(stale)}: run 'uv run scraper pack-bundle' in scraper/")

        val file = production.get().asFile
        if (!file.isFile) fail("there is no data/production-pack.json, the live pack this release is to ship")
        val signed = JsonSlurper().parse(file) as Map<*, *>
        val manifest = signed["manifest"] as String
        val key = keys.get().split(',').firstOrNull { it.substringBefore('=') == signed["key_id"] }?.substringAfter('=')
            ?: fail("data/production-pack.json is signed with '${signed["key_id"]}', which is not in ccCatalogKeys")
        val verified = Signature.getInstance("Ed25519").run {
            initVerify(KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(ED25519_PREFIX + Base64.getDecoder().decode(key))))
            update(sha256(manifest.toByteArray()))
            verify(Base64.getDecoder().decode(signed["signature"] as String))
        }
        if (!verified) fail("the signature of data/production-pack.json does not verify")

        val live = JsonSlurper().parseText(manifest) as Map<*, *>
        val other = entries - (live["parts"] as List<*>).map { it as Map<*, *> }.toSet()
        if (other.isNotEmpty()) fail("production does not serve the ${names(other)} in data/pack")
        if (listOf("version", "created_at").any { bundled[it] != live[it] }) fail("data/pack/manifest.json has another version or time than data/production-pack.json")
    }

    private fun names(entries: List<Map<*, *>>) = entries.joinToString { it["name"].toString() }
    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun fail(why: String): Nothing =
        throw GradleException("The bundled data pack cannot be released: $why. Deploy, run 'make pack-refresh', commit, then build the release. See app/README.md.")

    private companion object {
        /** The files of data-pack.md section 2, in the manifest's order. */
        val PARTS = listOf("bank_senders.json", "catalog.json", "fx_rates.json", "lounges.json", "mcc.json", "merchant_rules.json", "parse_rules.json", "scrub_rules.json", "sender_headers.bin", "templates.json", "wallets.json")

        /** What stands before the 32 raw bytes in an X.509 Ed25519 public key. */
        val ED25519_PREFIX = byteArrayOf(0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00)
    }
}

val checkReleasePack = tasks.register<CheckReleasePack>("checkReleasePack") {
    description = "Fails unless the data pack in data/pack is one that production signed (data/production-pack.json)."
    pack = rootProject.layout.projectDirectory.dir("../data/pack")
    production = rootProject.layout.projectDirectory.file("../data/production-pack.json")
    keys = catalogKeys.spec
}

val checkReleaseApiBaseUrl = failingCheck(
    "checkReleaseApiBaseUrl",
    "Fails when a release build has no https production API URL configured (ccApiBaseUrl), or a local one.",
    productionUrlProblem(prop("ccApiBaseUrl", "")),
)
val checkReleaseAppToken = failingCheck(
    "checkReleaseAppToken",
    "Fails when a release build has no app token configured (ccAppToken), or the local dev token.",
    prop("ccAppToken", "").trim().let { token ->
        val hint = "Set the Gradle property ccAppToken to the production app token. See app/README.md."
        when (token) {
            "" -> "ccAppToken is not set. $hint"
            localAppToken -> "ccAppToken is the committed local dev token. $hint"
            else -> null
        }
    },
)
val checkReleaseSigning = failingCheck(
    "checkReleaseSigning",
    "Fails when a release build has no signing key configured (key.properties or the CC_KEYSTORE_* and CC_KEY_* variables).",
    releaseSigning.problem,
)
val checkDebugApiTarget = failingCheck(
    "checkDebugApiTarget",
    "Fails when debugApiTarget is PRODUCTION and the production properties are missing or local.",
    if (debugApiTarget == ApiTarget.LOCAL) {
        null
    } else {
        listOfNotNull(
            productionUrlProblem(prop("ccApiBaseUrl", "")),
            "ccAppToken is not set.".takeIf { prop("ccAppToken", "").isBlank() },
            catalogKeys.problem,
        ).takeIf { it.isNotEmpty() }?.joinToString("\n", prefix = "debugApiTarget is PRODUCTION (app/app/build.gradle.kts), but:\n")
    },
)
// A LOCAL debug build has its own fixed values, so say so when production ones were passed. A task, not a
// configuration-time message: it also shows when the configuration cache is reused, and not on release builds.
val warnIgnoredApiProperties = tasks.register("warnIgnoredApiProperties") {
    description = "Warns when a LOCAL debug build is given production settings, which it ignores."
    val ignored = if (debugApiTarget != ApiTarget.LOCAL) {
        emptyList()
    } else {
        listOf("ccApiBaseUrl", "ccAppToken", "ccCatalogKeys").filter { findProperty(it) != null } +
            listOfNotNull("CC_CATALOG_KEYS".takeIf { providers.environmentVariable(it).isPresent })
    }
    doLast {
        if (ignored.isNotEmpty()) {
            logger.warn(
                "warning: debugApiTarget is LOCAL, so this debug build ignores ${ignored.joinToString()}. " +
                    "To use them, set val debugApiTarget = ApiTarget.PRODUCTION in app/app/build.gradle.kts.",
            )
        }
    }
}
tasks.configureEach {
    if (name == "packageRelease" || name == "packageReleaseBundle" || name == "assembleRelease" || name == "bundleRelease") {
        dependsOn(checkReleaseCatalogKeys, checkReleasePack, checkReleaseApiBaseUrl, checkReleaseAppToken, checkReleaseSigning)
    }
    if (name == "packageDebug" || name == "packageDebugBundle" || name == "assembleDebug" || name == "bundleDebug") {
        dependsOn(checkDebugApiTarget)
    }
    if (name == "preDebugBuild") dependsOn(warnIgnoredApiProperties)
}

fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
