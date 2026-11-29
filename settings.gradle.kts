pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
    plugins {
        id("com.android.application") version "8.7.3"
        kotlin("android") version "2.1.0"
        kotlin("jvm") version "2.1.0"
    }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "BuzzKill"
include(":core")
// The Android module needs the Android SDK. Set -PcoreOnly to build and test core without it.
if (!providers.gradleProperty("coreOnly").isPresent) include(":app")
