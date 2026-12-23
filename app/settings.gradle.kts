pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "cardmaxxing"

include(":core-model")
include(":core-parsing")
include(":core-domain")
include(":core-benefits")
include(":core-merchant")
include(":app")
