pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "mto-mobile"
include(":app")
include(":core:common")
include(":core:designsystem")
include(":core:auth")
include(":core:network")
include(":core:database")
include(":core:fieldproto")
include(":feature:production")
include(":feature:maintenance")
include(":feature:field")
include(":feature:inbox")
include(":feature:infrastructure")
 