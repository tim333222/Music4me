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
include(":core", ":app", ":hub")

// Planned Android modules (not yet created — see docs/ARCHITECTURE.md):
// Planned split once the app grows: ":data", ":subsonic", ":playback" (currently packages inside :app)
