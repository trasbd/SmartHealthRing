@file:Suppress("UnstableApiUsage")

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

rootProject.name = "RingBridge"
include(":app")
// NEW: code shared with other apps, in the trasbd-lib folder. It is a Git submodule, meaning a
// separate repository kept at one exact version. If the folder is empty, run
// "git submodule update --init".
// All of com.trasbd.lib moved there unchanged, plus the theme, PermissionCard,
// PermissionUiModel, StatusRow and HealthConnectWriteException.
include(":trasbd-lib")
