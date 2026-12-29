pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        // Google's mirror of Maven Central comes first: Central answers busy CI runners with HTTP 429.
        // Anything the mirror doesn't have still comes from mavenCentral().
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}

// CI saves ~/.gradle between runs. Without this, a release or a test job could reuse an earlier
// run's compiled code or test results instead of making its own.
buildCache {
    local {
        isEnabled = providers.environmentVariable("CI").orNull.isNullOrEmpty()
    }
}

rootProject.name = "ThystTV"
include(":app")
include(":baselineprofile")
