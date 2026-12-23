plugins {
    // AGP 9 compiles Kotlin itself (built-in Kotlin); no org.jetbrains.kotlin.android plugin.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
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
        buildConfigField("String", "API_BASE_URL", quoted(prop("ccApiBaseUrl", "http://10.0.2.2:8080")))
        buildConfigField("String", "APP_TOKEN", quoted(prop("ccAppToken", "")))
        buildConfigField("String", "CATALOG_KEY_ID", quoted(prop("ccCatalogKeyId", "")))
        buildConfigField("String", "CATALOG_PUBLIC_KEY", quoted(prop("ccCatalogPublicKey", "")))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.toVersion(libs.versions.jvm.target.get())
        targetCompatibility = JavaVersion.toVersion(libs.versions.jvm.target.get())
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    // ML Kit GenAI Prompt adapter (Gemini Nano through AICore) for the llm package.
    sourceSets {
        named("main") { kotlin.srcDir("src/mlkit/kotlin") }
    }

    lint {
        // Also lint the pure-JVM core modules the app ships, so an API newer than minSdk is caught there too.
        checkDependencies = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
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
}

fun prop(name: String, default: String): String = (findProperty(name) as String?) ?: default

fun quoted(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
