rootProject.name = "mutation-horde"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

// core: the headless controller, no IntelliJ Platform. cli: the command-line front-end, depends on core
// only. ui: the IntelliJ plugin, depends on core (ADR 0002).
include("core", "cli", "ui")

// A deliberately non-dynamic plugin that must fail the Plugin Verifier (release spec 10); built only for
// ui/verifier-fixture/check.sh, never part of the plugin or of `test`.
if (providers.gradleProperty("verifierFixture").orNull == "true") {
    include("verifier-fixture")
    project(":verifier-fixture").projectDir = file("ui/verifier-fixture")
}
