val plexOnly = providers.gradleProperty("plexOnly").orNull != null

pluginManagement {
    repositories {
        if (providers.gradleProperty("plexOnly").orNull == null) google()
        mavenCentral()
        gradlePluginPortal()
    }
    // Versions live here so each module loads plugins in its own classloader
    plugins {
        id("com.android.application") version "8.13.0"
        id("org.jetbrains.kotlin.android") version "2.2.21"
        id("org.jetbrains.kotlin.jvm") version "2.2.21"
        id("org.jetbrains.kotlin.plugin.compose") version "2.2.21"
        id("org.jetbrains.kotlin.plugin.serialization") version "2.2.21"
        id("org.jetbrains.compose") version "1.9.3"
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        if (!plexOnly) google()
        mavenCentral()
    }
}

rootProject.name = "binge-pilot"
include(":core")
include(":plex")
include(":jellyfin")
// -PplexOnly builds/tests the pure-Kotlin core, Plex and Jellyfin modules without the Android SDK
if (!plexOnly) include(":app")
// The phone app: app/'s logic with its own screens (mobile/build.gradle.kts)
if (!plexOnly) include(":mobile")
// -Pdesktop adds the Windows desktop app (desktop/); without it the Android build is unchanged
if (providers.gradleProperty("desktop").orNull != null) include(":desktop")
if (providers.gradleProperty("mtcli").orNull != null && file("tools/mtcli").exists()) include(":tools:mtcli")
