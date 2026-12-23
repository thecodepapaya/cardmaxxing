import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}

/** Shared contract fixtures (docs/specs/fixtures), read by JVM tests through the "fixtures.dir" system property. */
val fixturesDir: File = rootDir.resolve("../docs/specs/fixtures").canonicalFile
val jvmTargetVersion: String = libs.versions.jvm.target.get()

// Configuration shared by the pure-JVM modules. Each module applies the Kotlin JVM plugin itself.
subprojects {
    if (name.startsWith("core-")) {
        pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            extensions.configure<JavaPluginExtension> {
                sourceCompatibility = JavaVersion.toVersion(jvmTargetVersion)
                targetCompatibility = JavaVersion.toVersion(jvmTargetVersion)
            }
            extensions.configure<KotlinJvmProjectExtension> {
                compilerOptions {
                    jvmTarget.set(JvmTarget.fromTarget(jvmTargetVersion))
                    allWarningsAsErrors.set(false)
                }
            }
            tasks.withType<Test>().configureEach {
                useJUnitPlatform()
                systemProperty("fixtures.dir", fixturesDir.absolutePath)
                inputs.dir(fixturesDir).withPropertyName("fixtures").optional()
                testLogging {
                    events("failed", "skipped")
                    exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
                }
            }
        }
    }
}
