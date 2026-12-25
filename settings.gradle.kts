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
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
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
