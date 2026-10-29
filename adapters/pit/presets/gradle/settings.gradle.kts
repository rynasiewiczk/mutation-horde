rootProject.name = "pit-gradle-preset"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// The listener is built from source, so the preset needs no install step.
includeBuild("../../listener")
