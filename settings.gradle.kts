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
        // youtubedl-android releases are published to Maven Central, JitPack is kept as a
        // safety net for forks/pins that are only available there.
        maven(url = "https://jitpack.io")
    }
}

rootProject.name = "SeahorseDL"
include(":app")
