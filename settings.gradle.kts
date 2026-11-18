rootProject.name = "dart-mutation-testing"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// core: the headless controller, no IntelliJ Platform. cli: the command-line front-end, depends on core
// only. ui: the IntelliJ plugin, depends on core (ADR 0029).
include("core", "cli", "ui")
