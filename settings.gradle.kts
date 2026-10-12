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

rootProject.name = "MyMusic"

// Implemented and tested:
include(":core")

// Planned Android modules (not yet created — see docs/ARCHITECTURE.md):
// include(":data", ":subsonic", ":playback", ":app")
